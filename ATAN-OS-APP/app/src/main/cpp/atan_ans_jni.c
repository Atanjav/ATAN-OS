#define _POSIX_C_SOURCE 200809L
#include <jni.h>
#include <android/log.h>

#include <ans/engine.h>
#include <ans/elf_loader.h>
#include <ans/file_block_backend.h>
#include <ans/pl011.h>
#include <ans/virtio_blk.h>

#include <errno.h>
#include <fcntl.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <time.h>

#define ANS_ANDROID_LOG_TAG "ATAN_aNS"
#define ANS_GUEST_BASE UINT64_C(0x40000000)
#define ANS_GUEST_RAM_SIZE (256u * 1024u * 1024u)
#define ANS_KERNEL_MAX_BYTES (64u * 1024u * 1024u)
#define ANS_DISK_BYTES (16u * 1024u * 1024u)
#define ANS_UART_BASE UINT64_C(0x09000000)
#define ANS_VIRTIO_BASE UINT64_C(0x0a000000)

struct ans_android_runtime {
    struct ans_machine machine;
    struct ans_pl011 uart;
    struct ans_virtio_blk virtio;
    struct ans_file_block_backend disk;
    JavaVM *java_vm;
    jobject callback;
    jmethodID output_method;
    atomic_bool stop_requested;
    char output_line[512];
    size_t output_length;
    bool machine_started;
};

static void throw_state(JNIEnv *env, const char *message)
{
    jclass exception_class = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (exception_class != NULL)
        (*env)->ThrowNew(env, exception_class, message);
}

static void emit_uart_line(struct ans_android_runtime *runtime)
{
    JNIEnv *env = NULL;
    bool attached = false;
    jstring line;

    if (runtime == NULL || runtime->output_length == 0u) return;
    runtime->output_line[runtime->output_length] = '\0';
    __android_log_write(ANDROID_LOG_INFO, ANS_ANDROID_LOG_TAG, runtime->output_line);

    if (runtime->java_vm != NULL && runtime->callback != NULL
            && (*runtime->java_vm)->GetEnv(runtime->java_vm,
                    (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if ((*runtime->java_vm)->AttachCurrentThread(runtime->java_vm,
                &env, NULL) == JNI_OK)
            attached = true;
    }
    if (env != NULL && runtime->callback != NULL && runtime->output_method != NULL) {
        line = (*env)->NewStringUTF(env, runtime->output_line);
        if (line != NULL) {
            (*env)->CallVoidMethod(env, runtime->callback, runtime->output_method, line);
            (*env)->DeleteLocalRef(env, line);
        }
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    }
    if (attached)
        (void)(*runtime->java_vm)->DetachCurrentThread(runtime->java_vm);
    runtime->output_length = 0u;
}

static void uart_output(void *context, char character)
{
    struct ans_android_runtime *runtime =
            (struct ans_android_runtime *)context;
    if (runtime == NULL) return;
    if (character == '\r') return;
    if (character == '\n' || runtime->output_length + 1u >= sizeof(runtime->output_line)) {
        emit_uart_line(runtime);
        if (character == '\n') return;
    }
    runtime->output_line[runtime->output_length++] = character;
}

static bool read_kernel_file(const char *path, uint8_t **image_out, size_t *size_out)
{
    struct stat metadata;
    uint8_t *image;
    size_t offset = 0u;
    int descriptor;

    if (path == NULL || image_out == NULL || size_out == NULL) return false;
    descriptor = open(path, O_RDONLY | O_CLOEXEC);
    if (descriptor < 0) return false;
    if (fstat(descriptor, &metadata) != 0 || !S_ISREG(metadata.st_mode)
            || metadata.st_size <= 0
            || (uint64_t)metadata.st_size > ANS_KERNEL_MAX_BYTES) {
        (void)close(descriptor);
        return false;
    }
    image = (uint8_t *)malloc((size_t)metadata.st_size);
    if (image == NULL) {
        (void)close(descriptor);
        return false;
    }
    while (offset < (size_t)metadata.st_size) {
        ssize_t amount = read(descriptor, image + offset,
                              (size_t)metadata.st_size - offset);
        if (amount < 0 && errno == EINTR) continue;
        if (amount <= 0) {
            free(image);
            (void)close(descriptor);
            return false;
        }
        offset += (size_t)amount;
    }
    (void)close(descriptor);
    *image_out = image;
    *size_out = offset;
    return true;
}

static void destroy_runtime(JNIEnv *env, struct ans_android_runtime *runtime)
{
    if (runtime == NULL) return;
    if (runtime->machine.running)
        (void)ans_machine_stop(&runtime->machine);
    if (runtime->output_length != 0u) emit_uart_line(runtime);
    ans_machine_destroy(&runtime->machine);
    ans_file_block_backend_close(&runtime->disk);
    if (runtime->callback != NULL && env != NULL)
        (*env)->DeleteGlobalRef(env, runtime->callback);
    memset(runtime, 0, sizeof(*runtime));
    free(runtime);
}

JNIEXPORT jlong JNICALL
Java_org_atanos_mobile_AtanNativeRuntime_nativeCreate(
        JNIEnv *env, jobject self, jstring kernel_path, jstring disk_path)
{
    const char *kernel_name = NULL;
    const char *disk_name = NULL;
    uint8_t *kernel_image = NULL;
    size_t kernel_size = 0u;
    uint64_t entry = 0u;
    struct ans_android_runtime *runtime = NULL;
    enum ans_status status;
    jclass runtime_class;
    jmethodID output_method;

    if (kernel_path == NULL || disk_path == NULL) {
        throw_state(env, "مسار نواة ATAN أو ملف القرص غير محدد.");
        return 0;
    }
    kernel_name = (*env)->GetStringUTFChars(env, kernel_path, NULL);
    disk_name = (*env)->GetStringUTFChars(env, disk_path, NULL);
    if (kernel_name == NULL || disk_name == NULL) goto failure;

    runtime = (struct ans_android_runtime *)calloc(1u, sizeof(*runtime));
    if (runtime == NULL) {
        throw_state(env, "تعذر تخصيص حالة محرك aNS.");
        goto failure;
    }
    runtime->disk.file_descriptor = -1;
    atomic_init(&runtime->stop_requested, false);
    if ((*env)->GetJavaVM(env, &runtime->java_vm) != JNI_OK) {
        throw_state(env, "تعذر ربط JNI ببيئة Java.");
        goto failure;
    }
    runtime_class = (*env)->GetObjectClass(env, self);
    output_method = runtime_class == NULL ? NULL
            : (*env)->GetMethodID(env, runtime_class, "onNativeOutput",
                                  "(Ljava/lang/String;)V");
    if (runtime_class != NULL) (*env)->DeleteLocalRef(env, runtime_class);
    if (output_method == NULL) {
        throw_state(env, "واجهة استقبال سجل aNS غير متاحة.");
        goto failure;
    }
    runtime->output_method = output_method;
    runtime->callback = (*env)->NewGlobalRef(env, self);
    if (runtime->callback == NULL) goto failure;

    if (!read_kernel_file(kernel_name, &kernel_image, &kernel_size)) {
        throw_state(env, "تعذر قراءة ملف نواة ATAN ELF.");
        goto failure;
    }
    status = ans_machine_init_at(&runtime->machine, ANS_GUEST_BASE,
                                 ANS_GUEST_RAM_SIZE);
    if (status != ANS_OK) {
        throw_state(env, "تعذر تخصيص ذاكرة الضيف لمحرك aNS.");
        goto failure;
    }
    status = ans_machine_load_elf(&runtime->machine, kernel_image,
                                  kernel_size, &entry);
    free(kernel_image);
    kernel_image = NULL;
    if (status != ANS_OK) {
        throw_state(env, "رفض محمّل aNS ملف ELF أو نطاق ذاكرة النواة.");
        goto failure;
    }

    status = ans_file_block_backend_open(disk_name, ANS_DISK_BYTES,
                                         &runtime->disk);
    if (status != ANS_OK) {
        throw_state(env, "رفض aNS ملف atan-data.img: يجب أن يكون ملفاً موجوداً بحجم 16 MiB دون تعديل.");
        goto failure;
    }
    status = ans_pl011_attach(&runtime->machine, &runtime->uart,
                             ANS_UART_BASE, uart_output, runtime);
    if (status != ANS_OK) {
        throw_state(env, "تعذر إعداد جهاز PL011 في aNS.");
        goto failure;
    }
    status = ans_virtio_blk_attach(&runtime->machine, &runtime->virtio,
                                   ANS_VIRTIO_BASE, &runtime->disk.block);
    if (status != ANS_OK) {
        throw_state(env, "تعذر ربط جهاز VirtIO Block بملف القرص الدائم.");
        goto failure;
    }
    status = ans_machine_start(&runtime->machine);
    if (status != ANS_OK) {
        throw_state(env, "تعذر بدء معالج aNS.");
        goto failure;
    }
    runtime->machine_started = true;
    __android_log_print(ANDROID_LOG_INFO, ANS_ANDROID_LOG_TAG,
            "aNS machine prepared: entry=0x%llx RAM=%u MiB sectors=%llu",
            (unsigned long long)entry, 256u,
            (unsigned long long)runtime->disk.block.sector_count);

    (*env)->ReleaseStringUTFChars(env, kernel_path, kernel_name);
    (*env)->ReleaseStringUTFChars(env, disk_path, disk_name);
    return (jlong)(intptr_t)runtime;

failure:
    free(kernel_image);
    if (runtime != NULL) destroy_runtime(env, runtime);
    if (kernel_name != NULL) (*env)->ReleaseStringUTFChars(env, kernel_path, kernel_name);
    if (disk_name != NULL) (*env)->ReleaseStringUTFChars(env, disk_path, disk_name);
    return 0;
}

JNIEXPORT jint JNICALL
Java_org_atanos_mobile_AtanNativeRuntime_nativeRun(
        JNIEnv *env, jobject self, jlong handle)
{
    struct ans_android_runtime *runtime =
            (struct ans_android_runtime *)(intptr_t)handle;
    uint64_t executed = 0u;
    enum ans_status status = ANS_OK;
    (void)env;
    (void)self;

    if (runtime == NULL || !runtime->machine_started) return (jint)ANS_ERR_STATE;
    while (!atomic_load_explicit(&runtime->stop_requested, memory_order_acquire)) {
        status = ans_cpu_step(&runtime->machine);
        ++executed;
        if (status == ANS_OK) continue;
        if (status == ANS_CPU_YIELDED) {
            const struct timespec idle_delay = {0, 1000000L};
            (void)nanosleep(&idle_delay, NULL);
            status = ANS_OK;
            continue;
        }
        if (status == ANS_CPU_HALTED) break;
        __android_log_print(ANDROID_LOG_ERROR, ANS_ANDROID_LOG_TAG,
                "aNS CPU fault: status=%d pc=0x%llx insn=0x%08x executed=%llu",
                (int)status,
                (unsigned long long)runtime->machine.cpu.fault_pc,
                runtime->machine.cpu.fault_instruction,
                (unsigned long long)executed);
        {
            char message[160];
            (void)snprintf(message, sizeof(message),
                    "توقفت aNS عند PC=0x%llx بسبب تعليمة غير مدعومة 0x%08x (status=%d).",
                    (unsigned long long)runtime->machine.cpu.fault_pc,
                    runtime->machine.cpu.fault_instruction, (int)status);
            runtime->output_length = (size_t)snprintf(runtime->output_line,
                    sizeof(runtime->output_line), "%s", message);
            emit_uart_line(runtime);
        }
        break;
    }
    if (runtime->output_length != 0u) emit_uart_line(runtime);
    return (jint)status;
}

JNIEXPORT void JNICALL
Java_org_atanos_mobile_AtanNativeRuntime_nativeRequestStop(
        JNIEnv *env, jobject self, jlong handle)
{
    struct ans_android_runtime *runtime =
            (struct ans_android_runtime *)(intptr_t)handle;
    (void)env;
    (void)self;
    if (runtime != NULL)
        atomic_store_explicit(&runtime->stop_requested, true, memory_order_release);
}

JNIEXPORT void JNICALL
Java_org_atanos_mobile_AtanNativeRuntime_nativeDestroy(
        JNIEnv *env, jobject self, jlong handle)
{
    struct ans_android_runtime *runtime =
            (struct ans_android_runtime *)(intptr_t)handle;
    (void)self;
    destroy_runtime(env, runtime);
}
