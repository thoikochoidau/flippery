/*
 * vol_flip.c — Native ARM64 Display-Rotation-Aware Volume Button Flipper (Flippery / SwapD0D1)
 *
 * On a folded Samsung Galaxy Z Flip 5 (Cover Screen Display 1 & Swapped Display 0):
 *   - Hardware `gpio_keys_flex`  (/dev/input/event0) = KEY_VOLUMEUP   (115, closer to cameras)
 *   - Hardware `pmic_resin_flex` (/dev/input/event6) = KEY_VOLUMEDOWN (114, closer to hinge)
 *
 * Orientation mapping so TOP / RIGHT is ALWAYS Volume Up (+) and BOTTOM / LEFT is ALWAYS Volume Down (-):
 *   - ROTATION_0   (0 deg, upright, rocker on LEFT edge):   TOP=114, BOTTOM=115 -> FLIP (114 <-> 115)
 *   - ROTATION_90  (90 CCW, rocker on BOTTOM edge):         RIGHT=115, LEFT=114 -> NORMAL
 *   - ROTATION_180 (180 deg, rocker on RIGHT edge):         TOP=115, BOTTOM=114 -> NORMAL
 *   - ROTATION_270 (270 CCW, rocker on TOP edge):           RIGHT=114, LEFT=115 -> FLIP (114 <-> 115)
 *
 * Guarantees:
 *   - Tracks per-key pressed output code so rotating mid-press NEVER leaves a key stuck down.
 *   - Works 100% systemwide: Cover D1, Swapped D0, Camera, Lockscreen, AOD, Screen-off media,
 *     and Flippery's Vol Up + Vol Down Touch Lock combo.
 *   - Controlled by Settings.Global.flippery_vol_flip (default 1 = enabled; 0 = pass-through).
 *   - Crash/exit safety: kernel automatically releases EVIOCGRAB if fd closes.
 */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

#define LOG_DIR      "/data/adb/lspd/log"
#define PID_FILE     "/dev/.flippery_vol_flip.pid"
#define STATUS_FILE  "/dev/.flippery_vol_flip_state"
#define MAX_SRC_FDS  4

static volatile sig_atomic_t g_running = 1;
static volatile sig_atomic_t g_sig_cmd = -1; // -1=none, 1=enable, 0=disable

static int g_uinput_fd = -1;
static int g_src_fds[MAX_SRC_FDS];
static int g_src_count = 0;
static int g_enabled = 1; // Systemwide ON by default
static int g_rot = 0;     // Live display rotation 0/1/2/3 (default 0 = Cover upright -> flip!)

// Track exact emitted keycode while each physical key is held down (0 = not pressed)
static int g_held_out_for_up = 0;
static int g_held_out_for_down = 0;

static int should_flip_for_rot(int rot) {
    int r = rot & 3;
    return (r == 0 || r == 3) ? 1 : 0;
}

static void write_status(void) {
    int fd = open(STATUS_FILE, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        char buf[64];
        int n = snprintf(buf, sizeof(buf), "enabled=%d rot=%d flip=%d grabbed=%d\n",
                         g_enabled, g_rot & 3, should_flip_for_rot(g_rot), g_src_count);
        if (n > 0) (void)write(fd, buf, (size_t)n);
        close(fd);
    }
}

static void emit_key(int code, int value) {
    if (g_uinput_fd < 0) return;
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = EV_KEY;
    ev.code = (unsigned short)code;
    ev.value = value;
    (void)write(g_uinput_fd, &ev, sizeof(ev));

    memset(&ev, 0, sizeof(ev));
    ev.type = EV_SYN;
    ev.code = SYN_REPORT;
    ev.value = 0;
    (void)write(g_uinput_fd, &ev, sizeof(ev));
}

static void release_held_keys(void) {
    if (g_held_out_for_up) {
        emit_key(g_held_out_for_up, 0);
        g_held_out_for_up = 0;
    }
    if (g_held_out_for_down) {
        emit_key(g_held_out_for_down, 0);
        g_held_out_for_down = 0;
    }
}

static int setup_uinput_keys(void) {
    if (g_uinput_fd >= 0) return 0;
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -1;

    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, KEY_VOLUMEUP);
    ioctl(fd, UI_SET_KEYBIT, KEY_VOLUMEDOWN);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    strncpy(us.name, "flippery_vol_keys", UINPUT_MAX_NAME_SIZE - 1);
    us.id.bustype = BUS_HOST;
    us.id.vendor = 0x0001;
    us.id.product = 0x0002;
    us.id.version = 0x0001;

    if (ioctl(fd, UI_DEV_SETUP, &us) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        close(fd);
        return -1;
    }
    g_uinput_fd = fd;
    return 0;
}

static void destroy_uinput_keys(void) {
    release_held_keys();
    if (g_uinput_fd >= 0) {
        ioctl(g_uinput_fd, UI_DEV_DESTROY);
        close(g_uinput_fd);
        g_uinput_fd = -1;
    }
}

static int is_volume_device_name(const char *name) {
    return strcmp(name, "gpio_keys_flex") == 0
        || strcmp(name, "pmic_resin_flex") == 0;
}

static void release_src_devices(void) {
    release_held_keys();
    for (int i = 0; i < g_src_count; i++) {
        if (g_src_fds[i] >= 0) {
            ioctl(g_src_fds[i], EVIOCGRAB, 0);
            close(g_src_fds[i]);
            g_src_fds[i] = -1;
        }
    }
    g_src_count = 0;
    write_status();
}

static void grab_src_devices(void) {
    if (g_src_count >= 2) return;
    if (setup_uinput_keys() < 0) return;
    release_src_devices();

    DIR *dir = opendir("/sys/class/input");
    if (!dir) return;
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL && g_src_count < MAX_SRC_FDS) {
        if (strncmp(ent->d_name, "event", 5) != 0) continue;
        char name_path[256];
        snprintf(name_path, sizeof(name_path), "/sys/class/input/%s/device/name", ent->d_name);
        FILE *f = fopen(name_path, "r");
        if (!f) continue;
        char dev_name[128];
        dev_name[0] = '\0';
        if (fgets(dev_name, sizeof(dev_name), f) != NULL) {
            size_t len = strlen(dev_name);
            while (len > 0 && (dev_name[len - 1] == '\n' || dev_name[len - 1] == '\r')) {
                dev_name[--len] = '\0';
            }
        }
        fclose(f);
        if (!is_volume_device_name(dev_name)) continue;

        char dev_path[128];
        snprintf(dev_path, sizeof(dev_path), "/dev/input/%s", ent->d_name);
        int fd = open(dev_path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        if (ioctl(fd, EVIOCGRAB, 1) == 0) {
            g_src_fds[g_src_count++] = fd;
        } else {
            close(fd);
        }
    }
    closedir(dir);
    write_status();
}

static void handle_vol_event(const struct input_event *ev) {
    if (ev->type != EV_KEY) return;
    if (ev->code != KEY_VOLUMEUP && ev->code != KEY_VOLUMEDOWN) return;

    int *held_slot = (ev->code == KEY_VOLUMEUP) ? &g_held_out_for_up : &g_held_out_for_down;

    if (ev->value == 1) {
        // Key DOWN: decide mapped output keycode from live display rotation
        int flip = (g_enabled && should_flip_for_rot(g_rot));
        int out_code;
        if (flip) {
            out_code = (ev->code == KEY_VOLUMEUP) ? KEY_VOLUMEDOWN : KEY_VOLUMEUP;
        } else {
            out_code = ev->code;
        }
        *held_slot = out_code;
        emit_key(out_code, 1);
    } else if (ev->value == 2) {
        // Key REPEAT
        int out_code = *held_slot ? *held_slot : ev->code;
        emit_key(out_code, 2);
    } else if (ev->value == 0) {
        // Key UP: ALWAYS release the exact code that went DOWN!
        int out_code = *held_slot ? *held_slot : ev->code;
        *held_slot = 0;
        emit_key(out_code, 0);
    }
}

static int find_latest_module_log(char *out, size_t out_sz) {
    DIR *dir = opendir(LOG_DIR);
    if (!dir) return -1;
    struct dirent *ent;
    time_t best_mtime = 0;
    char best_path[512];
    best_path[0] = '\0';
    while ((ent = readdir(dir)) != NULL) {
        if (strncmp(ent->d_name, "modules_", 8) != 0) continue;
        char full[512];
        snprintf(full, sizeof(full), "%s/%s", LOG_DIR, ent->d_name);
        struct stat st;
        if (stat(full, &st) == 0 && st.st_mtime >= best_mtime) {
            best_mtime = st.st_mtime;
            strncpy(best_path, full, sizeof(best_path) - 1);
            best_path[sizeof(best_path) - 1] = '\0';
        }
    }
    closedir(dir);
    if (best_path[0] == '\0') return -1;
    strncpy(out, best_path, out_sz - 1);
    out[out_sz - 1] = '\0';
    return 0;
}

static int read_setting_enabled(void) {
    FILE *fp = popen("settings get global flippery_vol_flip 2>/dev/null", "r");
    if (!fp) return 1;
    char buf[32];
    buf[0] = '\0';
    if (fgets(buf, sizeof(buf), fp) != NULL) {
        pclose(fp);
        if (buf[0] == '0') return 0;
        return 1;
    }
    pclose(fp);
    return 1;
}

static void process_log_chunk(const char *buf, size_t len) {
    const char *p = buf;
    const char *end = buf + len;
    int changed = 0;
    while (p < end) {
        const char *hit = strstr(p, "SwapD0D1: VOL_ROT=");
        if (!hit || hit >= end) break;
        const char *vp = hit + 18;
        if (vp < end && *vp >= '0' && *vp <= '3') {
            int nr = (*vp - '0') & 3;
            if (nr != g_rot) {
                g_rot = nr;
                changed = 1;
            }
        }
        p = vp + 1;
    }
    if (changed) {
        write_status();
    }
}

static void on_term(int sig) { (void)sig; g_running = 0; }
static void on_usr1(int sig) { (void)sig; g_sig_cmd = 1; }
static void on_usr2(int sig) { (void)sig; g_sig_cmd = 0; }

int main(void) {
    signal(SIGTERM, on_term);
    signal(SIGINT, on_term);
    signal(SIGHUP, SIG_IGN);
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

    g_enabled = 1;
    g_rot = 0;
    grab_src_devices();

    if (read_setting_enabled() == 0) {
        g_enabled = 0;
        release_src_devices();
    }

    int inot_fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    int dir_wd = -1;
    int file_wd = -1;
    if (inot_fd >= 0) {
        dir_wd = inotify_add_watch(inot_fd, LOG_DIR, IN_CREATE | IN_MOVED_TO);
    }

    char cur_log[512];
    cur_log[0] = '\0';
    int log_fd = -1;
    if (find_latest_module_log(cur_log, sizeof(cur_log)) == 0) {
        log_fd = open(cur_log, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (log_fd >= 0) {
            lseek(log_fd, 0, SEEK_END);
            if (inot_fd >= 0) {
                file_wd = inotify_add_watch(inot_fd, cur_log, IN_MODIFY | IN_DELETE_SELF | IN_MOVE_SELF);
            }
        }
    }

    char read_buf[8192];
    char ev_buf[2048];
    struct input_event ievs[32];

    while (g_running) {
        if (g_sig_cmd == 1) {
            g_sig_cmd = -1;
            g_enabled = 1;
            grab_src_devices();
        } else if (g_sig_cmd == 0) {
            g_sig_cmd = -1;
            g_enabled = 0;
            release_src_devices();
        }

        if (g_enabled && g_src_count < 2) {
            grab_src_devices();
        }

        struct pollfd pfds[MAX_SRC_FDS + 1];
        int nfds = 0;
        for (int i = 0; i < g_src_count; i++) {
            pfds[nfds].fd = g_src_fds[i];
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }
        int inot_idx = -1;
        if (inot_fd >= 0) {
            inot_idx = nfds;
            pfds[nfds].fd = inot_fd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int ret = poll(pfds, nfds, 5000);
        if (ret < 0) {
            if (errno == EINTR) continue;
            usleep(50000);
            continue;
        }

        int need_regrab = 0;
        for (int i = 0; i < g_src_count; i++) {
            if (pfds[i].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                need_regrab = 1;
            } else if (pfds[i].revents & POLLIN) {
                ssize_t rn;
                while ((rn = read(pfds[i].fd, ievs, sizeof(ievs))) > 0) {
                    int cnt = (int)(rn / (ssize_t)sizeof(struct input_event));
                    for (int k = 0; k < cnt; k++) {
                        handle_vol_event(&ievs[k]);
                    }
                }
            }
        }
        if (need_regrab && g_enabled) {
            release_src_devices();
            grab_src_devices();
        }

        int need_reopen = 0;
        if (inot_idx >= 0 && (pfds[inot_idx].revents & POLLIN)) {
            ssize_t n = read(inot_fd, ev_buf, sizeof(ev_buf));
            ssize_t off = 0;
            while (n > 0 && off < n) {
                struct inotify_event *ie = (struct inotify_event *)(ev_buf + off);
                if (ie->wd == dir_wd || (ie->mask & (IN_DELETE_SELF | IN_MOVE_SELF))) {
                    need_reopen = 1;
                }
                off += sizeof(struct inotify_event) + ie->len;
            }
        }

        if (need_reopen || log_fd < 0) {
            char latest[512];
            if (find_latest_module_log(latest, sizeof(latest)) == 0) {
                if (strcmp(latest, cur_log) != 0 || log_fd < 0) {
                    if (file_wd >= 0 && inot_fd >= 0) {
                        inotify_rm_watch(inot_fd, file_wd);
                        file_wd = -1;
                    }
                    if (log_fd >= 0) close(log_fd);
                    strncpy(cur_log, latest, sizeof(cur_log) - 1);
                    cur_log[sizeof(cur_log) - 1] = '\0';
                    log_fd = open(cur_log, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
                    if (log_fd >= 0) {
                        lseek(log_fd, 0, SEEK_END);
                        if (inot_fd >= 0) {
                            file_wd = inotify_add_watch(inot_fd, cur_log, IN_MODIFY | IN_DELETE_SELF | IN_MOVE_SELF);
                        }
                    }
                }
            }
        }

        if (log_fd >= 0) {
            ssize_t rn;
            while ((rn = read(log_fd, read_buf, sizeof(read_buf) - 1)) > 0) {
                read_buf[rn] = '\0';
                process_log_chunk(read_buf, (size_t)rn);
            }
        }
    }

    release_src_devices();
    destroy_uinput_keys();
    if (log_fd >= 0) close(log_fd);
    if (inot_fd >= 0) close(inot_fd);
    unlink(PID_FILE);
    return 0;
}
