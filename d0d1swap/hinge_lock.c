/*
 * hinge_lock.c — Native ARM64 Systemwide Hinge Disabler Daemon (Flippery / zflip_dex_enabler)
 *
 * Exclusively grabs `/dev/input/event*` for `flip`, `certify_hall`, and `akm-digital-hall`
 * via Linux `EVIOCGRAB` and silently drains all evdev events in a zero-CPU `poll()` loop so
 * Android's EventHub, InputReader, FlexibleDeviceStateProvider, and FoldingSensorPolicy NEVER
 * receive hardware hinge/Hall/lid events — across Cover Screen (D1), Swapped Inner Display (D0),
 * Camera, sleep/wake, and full reboots.
 *
 * Systemwide behavior (default ON):
 *   - Enabled by default on startup (even at early boot before ActivityManager/Settings start).
 *   - Controlled by `Settings.Global.flippery_hinge_disabled`:
 *       unset / "null" / "1" -> Hinge DISABLED systemwide (EVIOCGRAB held 24/7)
 *       "0"                  -> Hinge re-enabled (EVIOCGRAB released)
 *   - Instant runtime override via signals:
 *       SIGUSR1 -> Grab immediately (disable hinge)
 *       SIGUSR2 -> Release immediately (re-enable hinge)
 */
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

static int count_hinge_devices_present(void) {
    DIR *dir = opendir("/sys/class/input");
    if (!dir) return 0;
    int count = 0;
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL) {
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

static int read_setting_disabled(void) {
    FILE *fp = popen("settings get global flippery_hinge_disabled 2>/dev/null", "r");
    if (!fp) return 1; // Default ON if settings service isn't up yet
    char buf[32];
    buf[0] = '\0';
    if (fgets(buf, sizeof(buf), fp) != NULL) {
        pclose(fp);
        if (buf[0] == '0') return 0; // Explicitly re-enabled by user
        return 1;                    // "1", "null", empty -> disabled systemwide
    }
    pclose(fp);
    return 1;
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

    // Grab IMMEDIATELY at startup (even at early boot before Settings service is ready!)
    g_desired_locked = 1;
    grab_hinge();

    // Respect explicit user override if Settings is already available
    if (read_setting_disabled() == 0) {
        g_desired_locked = 0;
        release_hinge();
    }

    char drain_buf[512];

    while (g_running) {
        if (g_sig_mode == 1) {
            g_sig_mode = -1;
            g_desired_locked = 1;
            grab_hinge();
        } else if (g_sig_mode == 0) {
            g_sig_mode = -1;
            g_desired_locked = 0;
            release_hinge();
        }

        if (g_desired_locked) {
            // Re-scan if any hinge evdev appeared late at boot or disconnected
            int present = count_hinge_devices_present();
            if (!g_locked || g_grab_count < present) {
                grab_hinge();
            }
        }

        struct pollfd pfds[MAX_GRAB_FDS];
        int nfds = 0;
        for (int i = 0; i < g_grab_count; i++) {
            pfds[nfds].fd = g_grab_fds[i];
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int ret = poll(pfds, nfds, 5000);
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
            grab_hinge();
        }
    }

    release_hinge();
    unlink(PID_FILE);
    return 0;
}
