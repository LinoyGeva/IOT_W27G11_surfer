#include <jni.h>
#include <sys/ioctl.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <fcntl.h>
#include <unistd.h>
#include <array>
#include <cerrno>
#include <cstring>
#include <fstream>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>
#include <memory>
extern "C" {
#include "rpihw.h"
}

// Functional userspace ABI from Raspberry Pi rpi-6.12.y bcm2835_smi.h.
// https://github.com/raspberrypi/linux/blob/rpi-6.12.y/include/linux/broadcom/bcm2835_smi.h
// No raw memory mapping or userspace DMA channel selection.
struct Settings {
    int width; bool pack;
    int readSetup, readHold, readPace, readStrobe;
    int writeSetup, writeHold, writePace, writeStrobe;
    bool dma, externalDreq;
    int readThreshold, writeThreshold, readPanic, writePanic;
};
static_assert(sizeof(Settings)==60, "Unexpected SMI ABI layout");
static constexpr unsigned GET=0x100, SET=0x101;

static void error(const std::string &what) { throw std::runtime_error(what+": "+strerror(errno)); }
static std::string readText(const char *path) {
    std::ifstream stream(path); return std::string(std::istreambuf_iterator<char>(stream), {});
}
static Settings settings(int fd) {
    std::array<unsigned char,256> buffer{}; buffer.fill(0xa5);
    if(ioctl(fd,GET,buffer.data())<0) error("SMI GET_SETTINGS");
    for(size_t i=sizeof(Settings);i<buffer.size();i++)
        if(buffer[i]!=0xa5) throw std::runtime_error("Unsupported SMI settings ABI size");
    if(buffer[4]>1 || buffer[40]>1 || buffer[41]>1) throw std::runtime_error("Unsupported SMI flag layout");
    Settings result{}; memcpy(&result,buffer.data(),sizeof(result));
    if(result.width<0||result.width>3 || result.writeStrobe<0||result.writeStrobe>127)
        throw std::runtime_error("Unsupported SMI settings values");
    return result;
}
struct Output {
    int fd=-1, gpio=18, cycles=20; bool configured=false; Settings original{};
    ~Output() {
        if(fd>=0) {
            if(configured) (void)ioctl(fd,SET,&original);
            (void)flock(fd,LOCK_UN); (void)::close(fd);
        }
    }
};
static void exception(JNIEnv *env,const std::exception &e) {
    env->ThrowNew(env->FindClass("java/io/IOException"),e.what());
}
extern "C" JNIEXPORT jstring JNICALL Java_org_aerovision_hub_NativeStatusPixels_report(JNIEnv *env,jobject) {
    std::ostringstream out;
    const auto *hw=rpi_hw_detect(); // Revision lookup only. Does not initialize rpi_ws281x.
    out<<"uid="<<getuid()<<" Pi="<<(hw?hw->desc:"unrecognized")<<"\n";
    for(const auto *path:{"/dev/mem","/dev/vcio","/dev/spidev0.0","/dev/smi"}) {
        errno=0; const int result=access(path,R_OK|W_OK);
        out<<path<<": "<<(result==0?"read/write access":"unavailable")
           <<(result<0?" errno="+std::to_string(errno)+" "+strerror(errno):"")<<"\n";
    }
    out<<"PWM: requires /dev/mem + verified peripheral/DMA reservation. No PWM output enabled.\n"
       <<"SPI0: requires configured spidev and GPIO10 MOSI; not routed to GPIO18.\n"
       <<"SMI candidate: GPIO18=SD10; kernel owns DMA. Requires reviewed one-pin overlay, module ABI and clock checks.\n"
       <<"rpi_ws281x sources linked for Android evaluation; init/render are never called.\n"
       <<"Physical output requires reviewed per-app SMI provisioning.\n"
       <<"Direct Pi 3.3V to 5V WS2812B DIN has no guaranteed high-level margin.";
    return env->NewStringUTF(out.str().c_str());
}
extern "C" JNIEXPORT jlong JNICALL Java_org_aerovision_hub_NativeStatusPixels_open(JNIEnv *env,jobject,jint gpio,jint cycles,jstring readiness) {
    try {
        if(gpio<8||gpio>23||cycles<8||cycles>40) throw std::runtime_error("Invalid SMI pin/timing");
        struct stat metadata{};
        const char *raw=env->GetStringUTFChars(readiness,nullptr);
        if(!raw) return 0;
        const std::string markerPath(raw);
        env->ReleaseStringUTFChars(readiness,raw);
        if(markerPath!="/data/misc/aerovision-pixels/ready" && markerPath!="/data/misc/aerovision-led-test/ready")
            throw std::runtime_error("Unsupported SMI readiness location");
        const char *marker=markerPath.c_str();
        if(stat(marker,&metadata)<0) error("Run SMI provisioning for this app first");
        if(metadata.st_uid!=0 || (metadata.st_mode&0022)) throw std::runtime_error("Readiness marker must be root-owned and not writable by app");
        if(readText(marker)!="SMI_GPIO="+std::to_string(gpio)+"\nCLOCK_HZ=125000000\n")
            throw std::runtime_error("GPIO/clock mismatch with reviewed SMI fixture setup");
        auto output=std::make_unique<Output>(); output->gpio=gpio; output->cycles=cycles;
        output->fd=::open("/dev/smi",O_RDWR|O_CLOEXEC);
        if(output->fd<0) error("Cannot open /dev/smi for this app");
        if(flock(output->fd,LOCK_EX|LOCK_NB)<0) error("SMI is already in use");
        output->original=settings(output->fd);
        Settings desired=output->original;
        desired.width=1; desired.pack=true; desired.dma=true; desired.externalDreq=false;
        desired.writeSetup=1; desired.writeHold=1; desired.writePace=1; desired.writeStrobe=cycles-3;
        desired.readThreshold=1; desired.writeThreshold=63; desired.readPanic=32; desired.writePanic=32;
        if(ioctl(output->fd,SET,&desired)<0) error("SMI WRITE_SETTINGS");
        output->configured=true;
        const Settings check=settings(output->fd);
        if(check.width!=1||!check.pack||!check.dma||check.externalDreq || check.writeSetup!=1 ||
           check.writeHold!=1||check.writePace!=1||check.writeStrobe!=cycles-3)
            throw std::runtime_error("SMI settings readback mismatch");
        return reinterpret_cast<jlong>(output.release());
    } catch(const std::exception &e) { exception(env,e); return 0; }
}
extern "C" JNIEXPORT void JNICALL Java_org_aerovision_hub_NativeStatusPixels_write(JNIEnv *env,jobject,jlong handle,jshortArray array) {
    try {
        auto *output=reinterpret_cast<Output*>(handle);
        if(!output||output->fd<0) throw std::runtime_error("SMI not open");
        const auto count=env->GetArrayLength(array);
        if(count<1000||count>20000||count%2) throw std::runtime_error("Invalid waveform length");
        std::vector<jshort> frame(static_cast<size_t>(count));
        env->GetShortArrayRegion(array,0,count,frame.data()); if(env->ExceptionCheck()) return;
        const auto mask=static_cast<uint16_t>(1U<<(output->gpio-8));
        for(auto value:frame) if(value!=0&&static_cast<uint16_t>(value)!=mask)
            throw std::runtime_error("Waveform targets an unselected SMI data line");
        const auto bytes=frame.size()*sizeof(jshort);
        const auto sent=::write(output->fd,frame.data(),bytes);
        if(sent<0) error("SMI kernel DMA write");
        if(static_cast<size_t>(sent)!=bytes) throw std::runtime_error("Short SMI transfer; hardware result unverified");
        // Allow final DMA/reset samples to drain before another frame or settings restore.
        usleep(static_cast<useconds_t>(frame.size()*output->cycles*8/1000+500));
    } catch(const std::exception &e) { exception(env,e); }
}
extern "C" JNIEXPORT void JNICALL Java_org_aerovision_hub_NativeStatusPixels_close(JNIEnv *,jobject,jlong handle) {
    delete reinterpret_cast<Output*>(handle);
}
