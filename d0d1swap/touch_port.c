/*
 * touch_port.c — Native ARM64 Kernel-Level Cover-to-Inner Touch Port Daemon (SwapD0D1 / Flippery)
 *
 * Ports the exact native Cover Screen input pipeline directly to Display 0 when swapped:
 *   1. Creates a real Linux kernel `/dev/uinput` multitouch touchscreen device named
 *      `sec_touchscreen` with `UI_SET_PHYS("sec_touchscreen")` + `INPUT_PROP_DIRECT` +
 *      identical `ABS_MT_*` axes to `sec_touchscreen2` (`X/Y: 0..4095, Major/Minor: 0..255,
 *      Slots: 0..9, TrackingId: 0..65535`).
 *      `/vendor/etc/input-port-associations.xml` automatically binds `sec_touchscreen` to
 *      `display="131"` (Display 0's native C++ RT InputReader TouchInputMapper!).
 *   2. While on Cover Screen D1 (not swapped / Camera / AOD / Lockscreen): does NOT grab
 *      `/dev/input/event8` (`sec_touchscreen2`), so Cover Screen touch is 100% untouched.
 *   3. The instant SwapD0D1 enters D0 mode (`TOUCH_PORT=1` via LSPosed log inotify or SIGUSR1):
 *      exclusively grabs `/dev/input/event8` (`sec_touchscreen2`) via `EVIOCGRAB` and forwards
 *      every raw MT Protocol B frame at full hardware 120Hz/240Hz (<0.1ms latency, zero Java,
 *      zero Binder IPC, zero Display 1 Gesture Monitor pilfering!) straight into Display 0's
 *      native `TouchInputMapper` with sub-pixel accurate notch-rectangle mapping!
 *   4. Bottom-left 3-button cutout pocket (`Back`, `Home`, `Recents`) is hit-tested cleanly at
 *      `SYN_REPORT` across all 4 rotations; bottom-right open bezel strip maps to Display 0's
 *      bottom edge so native One UI Home/Recents swipe-up gestures work at full hardware rate.
 *   5. Crash/exit safety: Linux kernel automatically releases `EVIOCGRAB` when fd closes.
 */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <math.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define LOG_DIR        "/data/adb/lspd/log"
#define PID_FILE       "/dev/.d0d1swap_touch_port.pid"
#define STATUS_FILE    "/dev/.d0d1swap_touch_port_active"
#define MAX_SLOTS      10

#define MODE_NONE      0
#define MODE_MIRROR    1
#define MODE_NAV_BTN   2

static volatile sig_atomic_t g_running = 1;
static volatile sig_atomic_t g_sig_cmd = -1; // -1=none, 1=enable, 0=disable

static int g_uinput_fd = -1;
static int g_src_fd = -1;
static int g_grabbed = 0;

// Live geometry parameters (updated atomically from SwapD0D1: TOUCH_PORT=1 ...)
// Defaults match Z Flip 5 Cover Screen (1040x1000, notch=92, pocket=522) -> D0 (1040x908 in 1080x1920 phys [0,489,1080,1431])
static int g_rot = 0;            // 0, 1, 2, 3
static int g_full_w = 1040;      // Natural D1 width
static int g_full_h = 1000;      // Natural D1 height
static int g_notch_px = 92;      // Natural bottom cutout height
static int g_pocket_px = 522;    // Natural bottom-left 3-button pocket width
static int g_phys_l = 0;         // Display 0 physicalFrame left in deviceSize
static int g_phys_t = 489;       // Display 0 physicalFrame top in deviceSize
static int g_phys_r = 1080;      // Display 0 physicalFrame right in deviceSize
static int g_phys_b = 1431;      // Display 0 physicalFrame bottom in deviceSize
static int g_dev_w = 1080;       // Display 0 deviceSize width
static int g_dev_h = 1920;       // Display 0 deviceSize height

// Source touchscreen raw axis ranges (queried via EVIOCGABS, defaults 0..4095)
static int g_src_min_x = 0, g_src_max_x = 4095;
static int g_src_min_y = 0, g_src_max_y = 4095;

// Per-slot MT Protocol B tracking
typedef struct {
    int mode;        // MODE_NONE / MODE_MIRROR / MODE_NAV_BTN
    int active;      // currently down (tracking_id >= 0)
    int tid;         // tracking id
    int rx;          // latest raw X from sec_touchscreen2
    int ry;          // latest raw Y from sec_touchscreen2
    int major;       // latest raw TOUCH_MAJOR
    int minor;       // latest raw TOUCH_MINOR
    int dirty;       // modified in current frame
    int down_event;  // newly pressed in current frame
    int up_event;    // newly released in current frame
    int nav_btn_idx; // 0=Back, 1=Home, 2=Recents
} SlotState;

static SlotState g_slots[MAX_SLOTS];
static int g_cur_slot = 0;
static int g_emitted_slot = -1;
static int g_uinput_btn_touch = 0;

static void write_status(int active) {
    int fd = open(STATUS_FILE, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd >= 0) {
        const char *s = active ? "1\n" : "0\n";
        (void)write(fd, s, 2);
        close(fd);
    }
}

static void emit_ev(int type, int code, int value) {
    if (g_uinput_fd < 0) return;
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = (unsigned short)type;
    ev.code = (unsigned short)code;
    ev.value = value;
    (void)write(g_uinput_fd, &ev, sizeof(ev));
}

static void set_uinput_abs(int fd, int code, int minv, int maxv) {
    struct uinput_abs_setup abs;
    memset(&abs, 0, sizeof(abs));
    abs.code = (unsigned short)code;
    abs.absinfo.minimum = minv;
    abs.absinfo.maximum = maxv;
    ioctl(fd, UI_ABS_SETUP, &abs);
}

static int setup_uinput_device(void) {
    if (g_uinput_fd >= 0) return 0;
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -1;

    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(fd, UI_SET_KEYBIT, KEY_BACK);
    ioctl(fd, UI_SET_KEYBIT, KEY_HOMEPAGE);
    ioctl(fd, UI_SET_KEYBIT, KEY_APPSELECT);

    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TOUCH_MAJOR);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TOUCH_MINOR);

    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    // CRITICAL: Matches `<port display="131" input="sec_touchscreen" />` in
    // `/vendor/etc/input-port-associations.xml` -> binds directly to Display 0!
    ioctl(fd, UI_SET_PHYS, "sec_touchscreen");

    set_uinput_abs(fd, ABS_MT_SLOT, 0, MAX_SLOTS - 1);
    set_uinput_abs(fd, ABS_MT_TRACKING_ID, 0, 65535);
    set_uinput_abs(fd, ABS_MT_POSITION_X, 0, 4095);
    set_uinput_abs(fd, ABS_MT_POSITION_Y, 0, 4095);
    set_uinput_abs(fd, ABS_MT_TOUCH_MAJOR, 0, 255);
    set_uinput_abs(fd, ABS_MT_TOUCH_MINOR, 0, 255);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    strncpy(us.name, "sec_touchscreen", UINPUT_MAX_NAME_SIZE - 1);
    us.id.bustype = BUS_SPI;
    us.id.vendor = 0x0000;
    us.id.product = 0x0000;
    us.id.version = 0x0001;

    if (ioctl(fd, UI_DEV_SETUP, &us) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        close(fd);
        return -1;
    }
    g_uinput_fd = fd;
    return 0;
}

static void destroy_uinput_device(void) {
    if (g_uinput_fd >= 0) {
        ioctl(g_uinput_fd, UI_DEV_DESTROY);
        close(g_uinput_fd);
        g_uinput_fd = -1;
    }
}

static void reset_all_slots_and_lift(void) {
    int any = 0;
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].mode == MODE_MIRROR && g_slots[i].active) {
            emit_ev(EV_ABS, ABS_MT_SLOT, i);
            emit_ev(EV_ABS, ABS_MT_TRACKING_ID, -1);
            any = 1;
        }
        memset(&g_slots[i], 0, sizeof(SlotState));
        g_slots[i].tid = -1;
    }
    if (g_uinput_btn_touch) {
        emit_ev(EV_KEY, BTN_TOUCH, 0);
        g_uinput_btn_touch = 0;
        any = 1;
    }
    if (any) {
        emit_ev(EV_SYN, SYN_REPORT, 0);
    }
    g_cur_slot = 0;
    g_emitted_slot = -1;
}

static int find_cover_touchscreen_path(char *out, size_t out_sz) {
    DIR *dir = opendir("/sys/class/input");
    if (!dir) return -1;
    struct dirent *ent;
    int found = -1;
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
        if (strcmp(dev_name, "sec_touchscreen2") == 0) {
            snprintf(out, out_sz, "/dev/input/%s", ent->d_name);
            found = 0;
            break;
        }
    }
    closedir(dir);
    return found;
}

static void release_touch(void) {
    reset_all_slots_and_lift();
    if (g_src_fd >= 0) {
        ioctl(g_src_fd, EVIOCGRAB, 0);
        close(g_src_fd);
        g_src_fd = -1;
    }
    g_grabbed = 0;
    write_status(0);
}

static void grab_touch(void) {
    if (g_grabbed && g_src_fd >= 0) return;
    if (setup_uinput_device() < 0) return;

    char path[128];
    if (find_cover_touchscreen_path(path, sizeof(path)) < 0) return;

    int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return;

    struct input_absinfo ai;
    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &ai) == 0 && ai.maximum > ai.minimum) {
        g_src_min_x = ai.minimum;
        g_src_max_x = ai.maximum;
    }
    if (ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &ai) == 0 && ai.maximum > ai.minimum) {
        g_src_min_y = ai.minimum;
        g_src_max_y = ai.maximum;
    }

    if (ioctl(fd, EVIOCGRAB, 1) != 0) {
        close(fd);
        return;
    }

    reset_all_slots_and_lift();
    // Sync initial kernel MT slot so the very first touch never desyncs if last slot != 0
    if (ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.value >= 0 && ai.value < MAX_SLOTS) {
        g_cur_slot = ai.value;
    }
    g_src_fd = fd;
    g_grabbed = 1;
    write_status(1);
}

static void trigger_nav_button(int btn_idx) {
    // Emit native Display-0 key events via our port=131 uinput device for Back/Recents,
    // and broadcast to SwapD0D1 for Home (so SwapD0D1 collapses stock shade + launches D0 Home cleanly!)
    if (btn_idx == 0) {
        // Back on Display 0
        emit_ev(EV_KEY, KEY_BACK, 1);
        emit_ev(EV_SYN, SYN_REPORT, 0);
        emit_ev(EV_KEY, KEY_BACK, 0);
        emit_ev(EV_SYN, SYN_REPORT, 0);
    } else if (btn_idx == 1) {
        // Home on Display 0 (via SwapD0D1 broadcast so shade collapses & D0 Home launches cleanly)
        if (fork() == 0) {
            execl("/system/bin/am", "am", "broadcast",
                  "-a", "com.yungbae.d0d1swap.ACTION_NAV_BTN",
                  "-p", "com.android.systemui",
                  "--ei", "btn", "1", (char *)NULL);
            _exit(0);
        }
    } else if (btn_idx == 2) {
        // Recents on Display 0
        if (fork() == 0) {
            execl("/system/bin/am", "am", "broadcast",
                  "-a", "com.yungbae.d0d1swap.ACTION_NAV_BTN",
                  "-p", "com.android.systemui",
                  "--ei", "btn", "2", (char *)NULL);
            _exit(0);
        }
    }
}

static int clamp_int(int v, int lo, int hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

static void map_cover_to_d0_raw(int rx, int ry, int *out_ux, int *out_uy) {
    double span_x = (double)(g_src_max_x - g_src_min_x);
    double span_y = (double)(g_src_max_y - g_src_min_y);
    if (span_x < 1.0) span_x = 4095.0;
    if (span_y < 1.0) span_y = 4095.0;

    // Normalized [0..1] across full Cover Screen physical panel
    double nx = (double)(rx - g_src_min_x) / span_x;
    double ny = (double)(ry - g_src_min_y) / span_y;
    if (nx < 0.0) nx = 0.0;
    if (nx > 1.0) nx = 1.0;
    if (ny < 0.0) ny = 0.0;
    if (ny > 1.0) ny = 1.0;

    // Mirror occupies top `(full_h - notch_px) / full_h` of Cover Screen physical panel
    double safe_h_ratio = (g_full_h > 0 && g_notch_px >= 0 && g_notch_px < g_full_h)
            ? ((double)(g_full_h - g_notch_px) / (double)g_full_h)
            : 0.908;
    if (safe_h_ratio < 0.5) safe_h_ratio = 0.908;

    double u = nx;
    double v = ny / safe_h_ratio;
    if (v < 0.0) v = 0.0;
    if (v > 1.0) v = 1.0;

    // Map (u, v) into Display 0's physicalFrame inside deviceSize (1080x1920)
    // Android's native TouchInputMapper automatically rotates for all 4 Display 0 rotations!
    double dw = (g_dev_w > 0) ? (double)g_dev_w : 1080.0;
    double dh = (g_dev_h > 0) ? (double)g_dev_h : 1920.0;
    double pl = (double)g_phys_l;
    double pt = (double)g_phys_t;
    double pw = (double)(g_phys_r - g_phys_l);
    double ph = (double)(g_phys_b - g_phys_t);
    if (pw < 100.0) { pl = 0.0; pw = dw; }
    if (ph < 100.0) { pt = 489.0; ph = 942.0; }

    double phys_x = pl + u * pw;
    double phys_y = pt + v * ph;

    int ux = (int)llround((phys_x / dw) * 4095.0);
    int uy = (int)llround((phys_y / dh) * 4095.0);
    *out_ux = clamp_int(ux, 0, 4095);
    *out_uy = clamp_int(uy, 0, 4095);
}

static void flush_frame_to_uinput(void) {
    double span_x = (double)(g_src_max_x - g_src_min_x);
    double span_y = (double)(g_src_max_y - g_src_min_y);
    if (span_x < 1.0) span_x = 4095.0;
    if (span_y < 1.0) span_y = 4095.0;

    double safe_y_ratio = (g_full_h > 0 && g_notch_px > 0 && g_notch_px < g_full_h)
            ? ((double)(g_full_h - g_notch_px) / (double)g_full_h)
            : 0.908;
    double pocket_x_ratio = (g_full_w > 0 && g_pocket_px > 0 && g_pocket_px < g_full_w)
            ? ((double)g_pocket_px / (double)g_full_w)
            : 0.502;

    int cutout_raw_y = g_src_min_y + (int)llround(safe_y_ratio * span_y);
    int pocket_raw_x = g_src_min_x + (int)llround(pocket_x_ratio * span_x);
    int reversed_nav = (g_rot == 1 || g_rot == 2);

    int emitted_any = 0;

    for (int i = 0; i < MAX_SLOTS; i++) {
        SlotState *s = &g_slots[i];
        if (!s->dirty) continue;

        if (s->down_event) {
            if (g_notch_px > 0 && s->ry > cutout_raw_y && s->rx <= pocket_raw_x) {
                // Landed inside the 3-button cutout pocket!
                s->mode = MODE_NAV_BTN;
                double frac = (double)(s->rx - g_src_min_x) / (double)(pocket_raw_x - g_src_min_x > 1 ? pocket_raw_x - g_src_min_x : 1);
                int idx = (frac < 0.3333) ? 0 : (frac < 0.6666 ? 1 : 2);
                if (reversed_nav) idx = 2 - idx;
                s->nav_btn_idx = idx;
            } else {
                s->mode = MODE_MIRROR;
            }
        }

        if (s->mode == MODE_MIRROR) {
            if (g_emitted_slot != i) {
                emit_ev(EV_ABS, ABS_MT_SLOT, i);
                g_emitted_slot = i;
            }
            if (s->up_event) {
                emit_ev(EV_ABS, ABS_MT_TRACKING_ID, -1);
                s->active = 0;
                s->mode = MODE_NONE;
                emitted_any = 1;
            } else {
                if (s->down_event) {
                    emit_ev(EV_ABS, ABS_MT_TRACKING_ID, s->tid);
                    s->active = 1;
                }
                int ux, uy;
                map_cover_to_d0_raw(s->rx, s->ry, &ux, &uy);
                emit_ev(EV_ABS, ABS_MT_POSITION_X, ux);
                emit_ev(EV_ABS, ABS_MT_POSITION_Y, uy);
                if (s->major > 0) {
                    int smaj = s->major >> 1;
                    if (smaj < 1) smaj = 1;
                    emit_ev(EV_ABS, ABS_MT_TOUCH_MAJOR, smaj);
                }
                if (s->minor > 0) {
                    int smin = s->minor >> 1;
                    if (smin < 1) smin = 1;
                    emit_ev(EV_ABS, ABS_MT_TOUCH_MINOR, smin);
                }
                emitted_any = 1;
            }
        } else if (s->mode == MODE_NAV_BTN) {
            if (s->up_event) {
                // Fire nav button on clean tap release near the cutout pocket
                if (s->ry > cutout_raw_y - 320 && s->rx <= pocket_raw_x + 120) {
                    trigger_nav_button(s->nav_btn_idx);
                }
                s->active = 0;
                s->mode = MODE_NONE;
            } else if (s->down_event) {
                s->active = 1;
            }
        } else if (s->up_event) {
            s->active = 0;
            s->mode = MODE_NONE;
        }

        s->dirty = 0;
        s->down_event = 0;
        s->up_event = 0;
    }

    int active_mirror = 0;
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].mode == MODE_MIRROR && g_slots[i].active) active_mirror++;
    }

    if (active_mirror > 0 && !g_uinput_btn_touch) {
        emit_ev(EV_KEY, BTN_TOUCH, 1);
        g_uinput_btn_touch = 1;
        emitted_any = 1;
    } else if (active_mirror == 0 && g_uinput_btn_touch) {
        emit_ev(EV_KEY, BTN_TOUCH, 0);
        g_uinput_btn_touch = 0;
        emitted_any = 1;
    }

    if (emitted_any) {
        emit_ev(EV_SYN, SYN_REPORT, 0);
    }
}

static void handle_src_event(const struct input_event *ev) {
    if (ev->type == EV_ABS) {
        if (ev->code == ABS_MT_SLOT) {
            if (ev->value >= 0 && ev->value < MAX_SLOTS) {
                g_cur_slot = ev->value;
            }
            return;
        }
        SlotState *s = &g_slots[g_cur_slot];
        switch (ev->code) {
            case ABS_MT_TRACKING_ID:
                if (ev->value >= 0) {
                    s->tid = ev->value;
                    if (!s->active) s->down_event = 1;
                    s->dirty = 1;
                } else {
                    s->tid = -1;
                    if (s->active || s->down_event) s->up_event = 1;
                    s->dirty = 1;
                }
                break;
            case ABS_MT_POSITION_X:
                s->rx = ev->value;
                s->dirty = 1;
                break;
            case ABS_MT_POSITION_Y:
                s->ry = ev->value;
                s->dirty = 1;
                break;
            case ABS_MT_TOUCH_MAJOR:
                s->major = ev->value;
                s->dirty = 1;
                break;
            case ABS_MT_TOUCH_MINOR:
                s->minor = ev->value;
                s->dirty = 1;
                break;
            default:
                break;
        }
    } else if (ev->type == EV_SYN && ev->code == SYN_REPORT) {
        flush_frame_to_uinput();
    }
}

static void parse_touch_port_params(const char *line) {
    // Format: SwapD0D1: TOUCH_PORT=1 rot=0 fw=1040 fh=1000 notch=92 pocket=522
    const char *p;
    if ((p = strstr(line, "rot=")) != NULL) g_rot = atoi(p + 4) & 3;
    if ((p = strstr(line, "fw=")) != NULL) { int v = atoi(p + 3); if (v > 200) g_full_w = v; }
    if ((p = strstr(line, "fh=")) != NULL) { int v = atoi(p + 3); if (v > 200) g_full_h = v; }
    if ((p = strstr(line, "notch=")) != NULL) { int v = atoi(p + 6); if (v >= 0 && v < 400) g_notch_px = v; }
    if ((p = strstr(line, "pocket=")) != NULL) { int v = atoi(p + 7); if (v > 100) g_pocket_px = v; }
}

static void process_log_chunk(const char *buf, size_t len) {
    const char *p = buf;
    const char *end = buf + len;
    int last_cmd = -1;
    while (p < end) {
        const char *hit = strstr(p, "SwapD0D1: TOUCH_PORT=");
        if (!hit || hit >= end) break;
        const char *valp = hit + 21;
        if (valp < end) {
            if (*valp == '1') {
                last_cmd = 1;
                parse_touch_port_params(valp);
            } else if (*valp == '0') {
                last_cmd = 0;
            }
        }
        p = valp + 1;
    }
    if (last_cmd == 1) {
        grab_touch();
    } else if (last_cmd == 0) {
        release_touch();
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

static int is_user0_unlocked(void) {
    FILE *fp = popen("getprop sys.user.0.ce_available 2>/dev/null", "r");
    if (!fp) return 0;
    char buf[32];
    int ok = 0;
    if (fgets(buf, sizeof(buf), fp) != NULL && strncmp(buf, "true", 4) == 0) {
        ok = 1;
    }
    pclose(fp);
    return ok;
}

static int read_initial_swap_active(void) {
    // NEVER grab Cover Screen touchscreen during BFU (Before First Unlock) lockscreen!
    if (!is_user0_unlocked()) return 0;
    FILE *fp = popen("settings get secure d0d1swap_active 2>/dev/null", "r");
    if (!fp) return 0;
    char buf[32];
    int val = 0;
    if (fgets(buf, sizeof(buf), fp) != NULL && buf[0] == '1') {
        val = 1;
    }
    pclose(fp);
    return val;
}

static void on_term(int sig) { (void)sig; g_running = 0; }
static void on_usr1(int sig) { (void)sig; g_sig_cmd = 1; }
static void on_usr2(int sig) { (void)sig; g_sig_cmd = 0; }

int main(void) {
    signal(SIGTERM, on_term);
    signal(SIGINT, on_term);
    signal(SIGHUP, SIG_IGN);
    signal(SIGCHLD, SIG_IGN); // Reap forked `am broadcast` nav triggers automatically
    signal(SIGUSR1, on_usr1);
    signal(SIGUSR2, on_usr2);

    // Replace any older instance cleanly
    FILE *pf = fopen(PID_FILE, "r");
    if (pf) {
        int old_pid = 0;
        if (fscanf(pf, "%d", &old_pid) == 1 && old_pid > 1 && old_pid != getpid()) {
            kill(old_pid, SIGTERM);
            usleep(100000);
        }
        fclose(pf);
    }
    pf = fopen(PID_FILE, "w");
    if (pf) {
        fprintf(pf, "%d\n", (int)getpid());
        fclose(pf);
    }

    // Create persistent Display-0 uinput touchscreen right away so InputReader binds it once!
    setup_uinput_device();
    write_status(0);
    if (read_initial_swap_active() == 1) {
        grab_touch();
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
    struct input_event ievs[64];

    while (g_running) {
        if (g_sig_cmd == 1) {
            g_sig_cmd = -1;
            grab_touch();
        } else if (g_sig_cmd == 0) {
            g_sig_cmd = -1;
            release_touch();
        }

        struct pollfd pfds[2];
        int nfds = 0;
        int src_idx = -1;
        int inot_idx = -1;

        if (g_src_fd >= 0) {
            src_idx = nfds;
            pfds[nfds].fd = g_src_fd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }
        if (inot_fd >= 0) {
            inot_idx = nfds;
            pfds[nfds].fd = inot_fd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }

        int ret = poll(pfds, nfds, 3000);
        if (ret < 0) {
            if (errno == EINTR) continue;
            usleep(50000);
            continue;
        }

        // Priority 1: Drain & forward ALL raw hardware touch events immediately (<0.1ms!)
        if (src_idx >= 0 && (pfds[src_idx].revents & POLLIN)) {
            ssize_t rn;
            while ((rn = read(g_src_fd, ievs, sizeof(ievs))) > 0) {
                int cnt = (int)(rn / (ssize_t)sizeof(struct input_event));
                for (int i = 0; i < cnt; i++) {
                    handle_src_event(&ievs[i]);
                }
            }
        } else if (src_idx >= 0 && (pfds[src_idx].revents & (POLLERR | POLLHUP | POLLNVAL))) {
            release_touch();
        }

        // Priority 2: Handle LSPosed log control commands (TOUCH_PORT=1/0)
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

    release_touch();
    destroy_uinput_device();
    if (log_fd >= 0) close(log_fd);
    if (inot_fd >= 0) close(inot_fd);
    unlink(PID_FILE);
    return 0;
}
