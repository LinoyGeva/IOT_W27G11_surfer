// Read-only discovery. Never calls ws2811_init/render or requests a GPIO line.
#include <jni.h>
#include <android/api-level.h>
#include <sys/system_properties.h>
#include <sys/utsname.h>
#include <sys/ioctl.h>
#include <fcntl.h>
#include <unistd.h>
#include <linux/gpio.h>
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <fstream>
#include <sstream>
#include <string>
extern "C" {
#include "rpi_ws281x/ws2811.h"
#include "rpi_ws281x/rpihw.h"
}

static void path_report(std::ostringstream &out, const char *path) {
    // O_RDONLY only: successful open is not proof of write, mmap or ioctl authority.
    errno = 0;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    out << path << ": ";
    if (fd < 0) out << "errno=" << errno << " " << strerror(errno);
    else { out << "read-open OK (write authority untested)"; close(fd); }
    out << '\n';
}

static std::string report() {
    std::ostringstream out;
    utsname kernel{};
    if (uname(&kernel) == 0) out << "kernel=" << kernel.sysname << " " << kernel.release << " " << kernel.machine << '\n';
    out << "uid=" << getuid() << " euid=" << geteuid() << " android_api=" << android_get_device_api_level() << '\n';
    for (const auto key : {"ro.build.display.id", "ro.build.version.release", "ro.build.version.incremental",
                           "ro.product.cpu.abi", "ro.emteria.version", "ro.build.version.emteria"}) {
        char value[PROP_VALUE_MAX]{};
        __system_property_get(key, value);
        out << key << '=' << (value[0] ? value : "<not exposed>") << '\n';
    }
    for (const auto path : {"/sys/fs/selinux/enforce", "/proc/self/attr/current", "/proc/self/status"}) {
        std::ifstream input(path);
        std::string line;
        out << path << ":\n";
        if (!input) out << "unreadable\n";
        while (std::getline(input, line)) {
            if (std::string(path) != "/proc/self/status" || line.rfind("Cap", 0) == 0 || line.rfind("NoNewPrivs:", 0) == 0)
                out << line << '\n';
        }
    }
    const rpi_hw_t *hw = rpi_hw_detect(); // Reads revision only, never maps hardware.
    out << "rpi_ws281x_detect=" << (hw ? hw->desc : "UNKNOWN: revision unavailable or not in upstream table") << '\n';
    for (const auto path : {"/dev/mem", "/dev/gpiomem", "/dev/vcio", "/dev/spidev0.0"}) path_report(out, path);
    for (int number = 0; number < 16; ++number) {
        std::string path = "/dev/gpiochip" + std::to_string(number);
        int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            if (errno != ENOENT) out << path << ": errno=" << errno << " " << strerror(errno) << '\n';
            continue;
        }
        gpiochip_info chip{};
        if (ioctl(fd, GPIO_GET_CHIPINFO_IOCTL, &chip) < 0) {
            out << path << ": chip info errno=" << errno << " " << strerror(errno) << '\n'; close(fd); continue;
        }
        out << path << " name=" << chip.name << " label=" << chip.label << " lines=" << chip.lines << '\n';
        // Offsets must be checked against the chip label; they are not assumed to be global BCM IDs.
        for (unsigned offset : {17U, 18U}) {
            if (offset >= chip.lines) continue;
            gpio_v2_line_info info{}; info.offset = offset;
            if (ioctl(fd, GPIO_V2_GET_LINEINFO_IOCTL, &info) == 0) {
                out << "  offset=" << offset << " name=" << info.name << " consumer=" << info.consumer
                    << " flags=" << info.flags << " v2=yes\n";
            } else {
                int v2error = errno;
                gpioline_info old{}; old.line_offset = offset;
                if (ioctl(fd, GPIO_GET_LINEINFO_IOCTL, &old) == 0)
                    out << "  offset=" << offset << " name=" << old.name << " consumer=" << old.consumer
                        << " flags=" << old.flags << " v2_errno=" << v2error << '\n';
                else out << "  offset=" << offset << " line-info errno=" << errno << " " << strerror(errno) << '\n';
            }
        }
        close(fd);
    }
    out << "RESULT=READ_ONLY; PIN/PWM/DMA OWNERSHIP AND WRITE AUTHORITY NOT APPROVED\n";
    // procfs SELinux labels may contain a trailing NUL; NewStringUTF would truncate there.
    std::string result = out.str();
    result.erase(std::remove(result.begin(), result.end(), '\0'), result.end());
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_aerovision_hub_NativePhysicalProbe_report(JNIEnv *env, jobject) {
    try { return env->NewStringUTF(report().c_str()); }
    catch (...) { return env->NewStringUTF("Native probe failed; no hardware writes were attempted"); }
}
#ifdef PHYSICAL_PROBE_CLI
#include <iostream>
int main() { std::cout << report(); return 0; }
#endif
