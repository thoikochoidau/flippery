/*
 * hinge_lock.c — Native ARM64 Systemwide Hinge Disabler & Anti-Blackout Guard (Flippery / zflip_dex_enabler)
 *
 * Exclusively grabs `/dev/input/event*` for `flip`, `certify_hall`, and `akm-digital-hall`
 * via Linux `EVIOCGRAB` and silently drains all evdev events in a zero-CPU `poll()` loop so
 * Android's EventHub, InputReader, FlexibleDeviceStateProvider, and FoldingSensorPolicy NEVER
 * receive stray hardware hinge/Hall/lid events — across Cover Screen (D1), Swapped Inner Display (D0),
 * Camera, sleep/wake, soft reboots, and full reboots.
 *
 * Anti-Blackout Guarantees (prevents DeviceState=3 OPENED blackout on Cover-only / closed phones):
 *   1. NEVER grabs at early boot before `sys.boot_completed=1`, `system_server` is up, AND
 *      `DeviceStateManagerService` has settled into a Cover-active state (0=CLOSED or 4=DUAL)
 *      when the phone is physically closed (`flip_status=0`) or main inner panel is disconnected
 *      (PBA fallback: `/sys/class/lcd/panel/window_type == ff ff ff` / `SDC_000000`).
 *   2. Watches `system_server` PID across soft reboots (`ctl.restart zygote`), KSU late-load,
 *      or `system_server` crashes: immediately releases `EVIOCGRAB` when `system_server` restarts
 *      so the new `InputReader` cleanly receives `hall_ic_open`'s initial `SW_LID=1` (CLOSED).
 *   3. Active self-heal: if `DeviceState` is EVER stuck in `2` (HALF_OPENED) or `3` (OPENED)
 *      while `flip_status == 0` OR main inner panel is disconnected, `hinge_lock` immediately
 *      releases `EVIOCGRAB`, resyncs `EV_SW / SW_LID=1` on the `"flip"` evdev node, wakes
 *      Cover Screen (Display 1), and waits until `DeviceState == 0` before grabbing again.
 *
 * Control:
 *   - `Settings.Global.flippery_hinge_disabled`:
 *       unset / "null" / "1" -> Hinge DISABLED systemwide (EVIOCGRAB held after safe settle)
 *       "0"                  -> Hinge re-enabled (EVIOCGRAB released)
 *   - Instant runtime override via signals:
 *       SIGUSR1 -> Desired locked = 1 (grabs once DeviceState is safe)
 *       SIGUSR2 -> Desired locked = 0 (releases EVIOCGRAB immediately)
 */
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define PID_FILE         "/dev/.d0d1swap_hinge_lock.pid"
#define STATUS_FILE_NEW  "/dev/.flippery_hinge_disabled"
#define STATUS_FILE_OLD  "/dev/.d0d1swap_hinge_locked"
#define MAX_GRAB_FDS     8

static volatile sig_atomic_t g_running = 1;
static volatile sig_atomic_t g_sig_mode = -1; // -1=none, 1=grab, 0=release

static int g_grab_fds[MAX_GRAB_FDS];
static int g_grab_count = 0;
static int g_locked = 0;
static int g_desired_locked = 1; // Systemwide disabled by default!

static long long now_mono_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return (long long)ts.tv_sec * 1000LL + (long long)(ts.tv_nsec / 1000000L);
}

static void write_file_str(const char *path, const char *s) {
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        (void)write(fd, s, strlen(s));
        close(fd);
    }
}

static void write_status(int locked) {
    const char *s = locked ? "1\n" : "0\n";
    write_file_str(STATUS_FILE_NEW, s);
    write_file_str(STATUS_FILE_OLD, s);
}

static int read_small_file(const char *path, char *buf, size_t sz) {
    if (!buf || sz == 0) return -1;
    buf[0] = '\0';
    FILE *f = fopen(path, "r");
    if (!f) return -1;
    size_t n = fread(buf, 1, sz - 1, f);
    fclose(f);
    buf[n] = '\0';
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == '\r' || buf[n - 1] == ' ')) {
        buf[--n] = '\0';
    }
    return 0;
}

static void release_hinge(void) {
    for (int i = 0; i < g_grab_count; i++) {
        if (g_grab_fds[i] >= 0) {
            ioctl(g_grab_fds[i], EVIOCGRAB, 0);
            close(g_grab_fds[i]);
            g_grab_fds[i] = -1;
        }
    }
    g_grab_count = 0;
    g_locked = 0;
    write_status(0);
}

static int is_hinge_device_name(const char *name) {
    return strcmp(name, "flip") == 0
        || strcmp(name, "certify_hall") == 0
        || strcmp(name, "akm-digital-hall") == 0;
}

static int find_event_device_by_name(const char *target, char *out_path, size_t out_sz) {
    DIR *dir = opendir("/sys/class/input");
    if (!dir) return -1;
    struct dirent *ent;
    int found = -1;
    while ((ent = readdir(dir)) != NULL) {
        if (strncmp(ent->d_name, "event", 5) != 0) continue;
        char name_path[256];
        snprintf(name_path, sizeof(name_path), "/sys/class/input/%s/device/name", ent->d_name);
        char dev_name[128];
        if (read_small_file(name_path, dev_name, sizeof(dev_name)) != 0) continue;
        if (strcmp(dev_name, target) == 0) {
            snprintf(out_path, out_sz, "/dev/input/%s", ent->d_name);
            found = 0;
            break;
        }
    }
    closedir(dir);
    return found;
}

static int count_hinge_devices_present(void) {
    DIR *dir = opendir("/sys/class/input");
    if (!dir) return 0;
    int count = 0;
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL) {
        if (strncmp(ent->d_name, "event", 5) != 0) continue;
        char name_path[256];
        snprintf(name_path, sizeof(name_path), "/sys/class/input/%s/device/name", ent->d_name);
        char dev_name[128];
        if (read_small_file(name_path, dev_name, sizeof(dev_name)) != 0) continue;
        if (is_hinge_device_name(dev_name)) count++;
    }
    closedir(dir);
    return count;
}

static void grab_hinge(void) {
    int present = count_hinge_devices_present();
    if (g_locked && g_grab_count > 0 && g_grab_count >= present) {
        return;
    }
    release_hinge();

    DIR *dir = opendir("/sys/class/input");
    if (!dir) return;
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL && g_grab_count < MAX_GRAB_FDS) {
        if (strncmp(ent->d_name, "event", 5) != 0) continue;
        char name_path[256];
        snprintf(name_path, sizeof(name_path), "/sys/class/input/%s/device/name", ent->d_name);
        char dev_name[128];
        if (read_small_file(name_path, dev_name, sizeof(dev_name)) != 0) continue;
        if (!is_hinge_device_name(dev_name)) continue;

        char dev_path[128];
        snprintf(dev_path, sizeof(dev_path), "/dev/input/%s", ent->d_name);
        int fd = open(dev_path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (ioctl(fd, EVIOCGRAB, 1) == 0) {
            g_grab_fds[g_grab_count++] = fd;
        } else {
            close(fd);
        }
    }
    closedir(dir);
    g_locked = (g_grab_count > 0);
    write_status(g_locked ? 1 : 0);
}

/* Pure /proc scan (zero forks) to detect system_server startup or restart (e.g., zygote restart). */
static int get_system_server_pid(void) {
    DIR *dir = opendir("/proc");
    if (!dir) return -1;
    struct dirent *ent;
    int found_pid = -1;
    while ((ent = readdir(dir)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        char path[64];
        snprintf(path, sizeof(path), "/proc/%s/cmdline", ent->d_name);
        char cmd[64];
        if (read_small_file(path, cmd, sizeof(cmd)) == 0 && strcmp(cmd, "system_server") == 0) {
            found_pid = atoi(ent->d_name);
            break;
        }
    }
    closedir(dir);
    return found_pid;
}

static int run_cmd_first_line(const char *cmd, char *buf, size_t sz) {
    if (!buf || sz == 0) return -1;
    buf[0] = '\0';
    FILE *fp = popen(cmd, "r");
    if (!fp) return -1;
    int ok = (fgets(buf, (int)sz, fp) != NULL) ? 0 : -1;
    pclose(fp);
    if (ok == 0) {
        size_t len = strlen(buf);
        while (len > 0 && (buf[len - 1] == '\n' || buf[len - 1] == '\r' || buf[len - 1] == ' ')) {
            buf[--len] = '\0';
        }
    }
    return ok;
}

static int is_boot_completed(void) {
    char buf[32];
    if (run_cmd_first_line("getprop sys.boot_completed 2>/dev/null", buf, sizeof(buf)) == 0) {
        return (strcmp(buf, "1") == 0) ? 1 : 0;
    }
    return 0;
}

static int get_device_state(void) {
    char buf[64];
    if (run_cmd_first_line("cmd device_state print-state 2>/dev/null", buf, sizeof(buf)) != 0) {
        return -1;
    }
    if (!isdigit((unsigned char)buf[0])) return -1;
    return atoi(buf);
}

/* Returns 1 if hardware Hall sensor reports physically CLOSED, 0 if OPEN, -1 if unknown. */
static int is_flip_physically_closed(void) {
    char buf[32];
    if (read_small_file("/sys/class/sec/hall_ic/flip_status", buf, sizeof(buf)) == 0) {
        if (buf[0] == '0') return 1; // Samsung hall_ic: 0 = CLOSED
        if (buf[0] == '1') return 0; // 1 = OPEN
    }
    return -1;
}

/* Returns 1 if Display 0 (inner panel) is physically disconnected / PBA dummy fallback. */
static int is_main_panel_disconnected(void) {
    char wt[64];
    if (read_small_file("/sys/class/lcd/panel/window_type", wt, sizeof(wt)) == 0) {
        if (strncmp(wt, "ff ff ff", 8) == 0 || strncmp(wt, "00 00 00", 8) == 0) {
            return 1;
        }
    }
    char lt[64];
    if (read_small_file("/sys/class/lcd/panel/lcd_type", lt, sizeof(lt)) == 0) {
        if (strncmp(lt, "SDC_000000", 10) == 0) {
            return 1;
        }
    }
    return 0;
}

static int read_setting_disabled(int *out_known) {
    char buf[32];
    if (out_known) *out_known = 0;
    if (run_cmd_first_line("settings get global flippery_hinge_disabled 2>/dev/null", buf, sizeof(buf)) == 0
        && buf[0] != '\0') {
        if (out_known) *out_known = 1;
        if (buf[0] == '0') return 0; // Explicitly re-enabled by user
        return 1;                    // "1", "null" -> disabled systemwide
    }
    return 1;
}

static void write_ev(int fd, unsigned short type, unsigned short code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type;
    ev.code = code;
    ev.value = value;
    (void)write(fd, &ev, sizeof(ev));
}

/*
 * Cleanly release EVIOCGRAB, pulse SW_LID 0->1 on the `flip` evdev node so Android's
 * InputReader + FlexibleDeviceStateProvider immediately transition DeviceState 3/2 -> 0 (CLOSED)
 * and re-enable Cover Screen (Display 1), then wake Display 1.
 */
static void resync_lid_closed_and_wake(void) {
    release_hinge();

    char flip_path[128];
    if (find_event_device_by_name("flip", flip_path, sizeof(flip_path)) == 0) {
        int fd = open(flip_path, O_WRONLY | O_CLOEXEC);
        if (fd >= 0) {
            write_ev(fd, EV_SW, SW_LID, 0);
            write_ev(fd, EV_SYN, SYN_REPORT, 0);
            usleep(150000);
            write_ev(fd, EV_SW, SW_LID, 1);
            write_ev(fd, EV_SYN, SYN_REPORT, 0);
            close(fd);
        }
    }

    // Wake Cover Screen so user immediately sees lockscreen/UI if they were trying to wake a black screen
    usleep(350000);
    int st = get_device_state();
    if (st == 0) {
        (void)system("input keyevent 224 >/dev/null 2>&1");
    }
}

static void on_term(int sig) {
    (void)sig;
    g_running = 0;
}

static void on_usr1(int sig) {
    (void)sig;
    g_sig_mode = 1;
}

static void on_usr2(int sig) {
    (void)sig;
    g_sig_mode = 0;
}

int main(void) {
    signal(SIGTERM, on_term);
    signal(SIGINT, on_term);
    signal(SIGHUP, SIG_IGN);
    signal(SIGCHLD, SIG_IGN);
    signal(SIGUSR1, on_usr1);
    signal(SIGUSR2, on_usr2);

    // Replace any older instance cleanly
    FILE *pf = fopen(PID_FILE, "r");
    if (pf) {
        int old_pid = 0;
        if (fscanf(pf, "%d", &old_pid) == 1 && old_pid > 1 && old_pid != getpid()) {
            kill(old_pid, SIGTERM);
            usleep(80000);
        }
        fclose(pf);
    }
    pf = fopen(PID_FILE, "w");
    if (pf) {
        fprintf(pf, "%d\n", (int)getpid());
        fclose(pf);
    }

    // CRITICAL ANTI-BLACKOUT: NEVER grab immediately at early boot!
    // Wait until system_server & DeviceStateManagerService settle into CLOSED (0) or DUAL (4).
    g_desired_locked = 1;
    write_status(0);

    int settings_loaded = 0;
    int last_ss_pid = get_system_server_pid();
    long long ss_seen_ms = now_mono_ms();
    long long last_state_check_ms = 0;
    long long last_heal_ms = 0;
    int stuck_open_strikes = 0;
    int main_disconnected = is_main_panel_disconnected();

    char drain_buf[512];

    while (g_running) {
        if (g_sig_mode == 1) {
            g_sig_mode = -1;
            g_desired_locked = 1;
            last_state_check_ms = 0; // Verify DeviceState immediately before grabbing
        } else if (g_sig_mode == 0) {
            g_sig_mode = -1;
            g_desired_locked = 0;
            release_hinge();
        }

        long long now = now_mono_ms();

        // 1. Detect system_server startup or restart (zygote restart / KSU late-load / crash)
        int cur_ss_pid = get_system_server_pid();
        if (cur_ss_pid != last_ss_pid) {
            if (g_locked) {
                // Immediately release EVIOCGRAB so new InputReader can read SW_LID=1 cleanly!
                release_hinge();
            }
            last_ss_pid = cur_ss_pid;
            ss_seen_ms = now;
            stuck_open_strikes = 0;
            last_state_check_ms = 0;
            main_disconnected = is_main_panel_disconnected();
        }

        // 2. Periodically verify DeviceState (every 2s while settling/unlocked, every 10s when healthy & locked)
        long long check_interval = (!g_locked || (now - ss_seen_ms) < 35000LL) ? 2000LL : 10000LL;
        if (cur_ss_pid > 0 && (last_state_check_ms == 0 || (now - last_state_check_ms) >= check_interval)) {
            last_state_check_ms = now;

            int boot_done = is_boot_completed();
            if (boot_done && !settings_loaded) {
                int known = 0;
                int disabled = read_setting_disabled(&known);
                if (known) {
                    settings_loaded = 1;
                    g_desired_locked = disabled;
                    if (!g_desired_locked && g_locked) {
                        release_hinge();
                    }
                }
            }

            int st = get_device_state();
            int flip_closed = is_flip_physically_closed();
            int must_be_cover = (flip_closed == 1) || (main_disconnected == 1);

            if ((st == 2 || st == 3) && must_be_cover) {
                // DANGER: DeviceState is HALF_OPENED/OPENED while lid is closed or inner panel is missing!
                // Never hold EVIOCGRAB in this state, and actively resync SW_LID=1 to prevent blackout.
                if (g_locked) {
                    release_hinge();
                }
                stuck_open_strikes++;
                // Allow 1 grace check right after system_server starts; then heal immediately (max every 4s)
                if (stuck_open_strikes >= 2 && (last_heal_ms == 0 || (now - last_heal_ms) >= 4000LL)) {
                    last_heal_ms = now;
                    resync_lid_closed_and_wake();
                }
            } else if (st == 0 || st == 4) {
                stuck_open_strikes = 0;
                // SAFE TO GRAB: Cover Screen (Display 1) is enabled!
                if (g_desired_locked && boot_done) {
                    int present = count_hinge_devices_present();
                    if (!g_locked || g_grab_count < present) {
                        grab_hinge();
                    }
                }
            } else if (st >= 0 && !must_be_cover) {
                stuck_open_strikes = 0;
                // Normal phone with working inner display and physically open: only grab after boot_completed
                if (g_desired_locked && boot_done) {
                    int present = count_hinge_devices_present();
                    if (!g_locked || g_grab_count < present) {
                        grab_hinge();
                    }
                }
            } else {
                // DeviceState service not ready yet (-1): keep ungrabbed until ready
                if (g_locked) {
                    release_hinge();
                }
            }
        }

        // 3. Zero-CPU poll loop draining grabbed hinge evdev nodes (or sleeping cleanly when ungrabbed)
        struct pollfd pfds[MAX_GRAB_FDS];
        int nfds = 0;
        for (int i = 0; i < g_grab_count; i++) {
            pfds[nfds].fd = g_grab_fds[i];
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int timeout_ms = (!g_locked || (now - ss_seen_ms) < 35000LL) ? 2000 : 5000;
        int ret = poll(pfds, nfds, timeout_ms);
        if (ret < 0) {
            if (errno == EINTR) continue;
            usleep(100000);
            continue;
        }

        int need_regrab = 0;
        for (int i = 0; i < nfds; i++) {
            if (pfds[i].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                need_regrab = 1;
            } else if (pfds[i].revents & POLLIN) {
                while (read(pfds[i].fd, drain_buf, sizeof(drain_buf)) > 0) {}
            }
        }
        if (need_regrab && g_desired_locked) {
            release_hinge();
            last_state_check_ms = 0; // Re-verify DeviceState before re-grabbing
        }
    }

    release_hinge();
    unlink(PID_FILE);
    return 0;
}
