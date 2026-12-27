#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static void free_string_array(char **arr, jsize count) {
    if (!arr) return;
    for (jsize i = 0; i < count; ++i) {
        free(arr[i]);
    }
    free(arr);
}

static char **to_c_string_array(JNIEnv *env, jobjectArray jarr, jsize *out_count) {
    if (!jarr) {
        *out_count = 0;
        char **empty = (char **) calloc(1, sizeof(char *));
        return empty;
    }
    jsize len = (*env)->GetArrayLength(env, jarr);
    *out_count = len;
    char **carr = (char **) calloc((size_t) len + 1, sizeof(char *));
    if (!carr) return NULL;
    for (jsize i = 0; i < len; ++i) {
        jstring jstr = (jstring) (*env)->GetObjectArrayElement(env, jarr, i);
        if (jstr) {
            const char *utf = (*env)->GetStringUTFChars(env, jstr, NULL);
            if (utf) {
                carr[i] = strdup(utf);
                (*env)->ReleaseStringUTFChars(env, jstr, utf);
            } else {
                carr[i] = strdup("");
            }
            (*env)->DeleteLocalRef(env, jstr);
        } else {
            carr[i] = strdup("");
        }
    }
    carr[len] = NULL;
    return carr;
}

JNIEXPORT jintArray JNICALL
Java_com_neuron_ai_data_terminal_NativePtyBridge_nativeSpawnPty(
        JNIEnv *env,
        jobject thiz,
        jobjectArray jargv,
        jobjectArray jenvp,
        jstring jcwd,
        jint rows,
        jint cols) {
    (void) thiz;
    if (!jargv) return NULL;

    jsize argc = 0;
    jsize envc = 0;
    char **argv = to_c_string_array(env, jargv, &argc);
    char **envp = to_c_string_array(env, jenvp, &envc);
    if (!argv || argc == 0 || !argv[0]) {
        free_string_array(argv, argc);
        free_string_array(envp, envc);
        return NULL;
    }

    const char *cwd = jcwd ? (*env)->GetStringUTFChars(env, jcwd, NULL) : NULL;

    int master_fd = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master_fd < 0) {
        master_fd = posix_openpt(O_RDWR | O_NOCTTY);
    }
    if (master_fd < 0) {
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        free_string_array(argv, argc);
        free_string_array(envp, envc);
        return NULL;
    }

    if (grantpt(master_fd) != 0 || unlockpt(master_fd) != 0) {
        close(master_fd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        free_string_array(argv, argc);
        free_string_array(envp, envc);
        return NULL;
    }

    char pts_name[128] = {0};
    if (ptsname_r(master_fd, pts_name, sizeof(pts_name)) != 0) {
        close(master_fd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        free_string_array(argv, argc);
        free_string_array(envp, envc);
        return NULL;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 32);
    ws.ws_col = (unsigned short) (cols > 0 ? cols : 100);
    ioctl(master_fd, TIOCSWINSZ, &ws);

    pid_t pid = fork();
    if (pid < 0) {
        close(master_fd);
        if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
        free_string_array(argv, argc);
        free_string_array(envp, envc);
        return NULL;
    }

    if (pid == 0) {
        close(master_fd);
        setsid();

        int slave_fd = open(pts_name, O_RDWR);
        if (slave_fd < 0) {
            _exit(126);
        }
        ioctl(slave_fd, TIOCSCTTY, 0);

        struct termios tio;
        if (tcgetattr(slave_fd, &tio) == 0) {
            tio.c_iflag |= IUTF8;
            tcsetattr(slave_fd, TCSANOW, &tio);
        }
        ioctl(slave_fd, TIOCSWINSZ, &ws);

        dup2(slave_fd, STDIN_FILENO);
        dup2(slave_fd, STDOUT_FILENO);
        dup2(slave_fd, STDERR_FILENO);
        if (slave_fd > STDERR_FILENO) {
            close(slave_fd);
        }

        long max_fd = sysconf(_SC_OPEN_MAX);
        if (max_fd < 0 || max_fd > 4096) max_fd = 1024;
        for (int fd = 3; fd < (int) max_fd; ++fd) {
            close(fd);
        }

        signal(SIGINT, SIG_DFL);
        signal(SIGQUIT, SIG_DFL);
        signal(SIGTERM, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        signal(SIGPIPE, SIG_DFL);

        if (cwd && cwd[0] != '\0') {
            (void) chdir(cwd);
        }

        execve(argv[0], argv, envp);
        const char *msg = "neuron_pty: execve failed\n";
        (void) write(STDERR_FILENO, msg, strlen(msg));
        _exit(127);
    }

    if (cwd) (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
    free_string_array(argv, argc);
    free_string_array(envp, envc);

    jintArray result = (*env)->NewIntArray(env, 2);
    if (!result) {
        close(master_fd);
        kill((pid_t) (-pid), SIGKILL);
        kill((pid_t) pid, SIGKILL);
        waitpid((pid_t) pid, NULL, WNOHANG);
        return NULL;
    }
    jint pair[2] = { (jint) master_fd, (jint) pid };
    (*env)->SetIntArrayRegion(env, result, 0, 2, pair);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_terminal_NativePtyBridge_nativeWaitForPid(
        JNIEnv *env,
        jobject thiz,
        jint pid) {
    (void) env;
    (void) thiz;
    if (pid <= 0) return -1;
    int status = 0;
    pid_t r;
    do {
        r = waitpid((pid_t) pid, &status, 0);
    } while (r < 0 && errno == EINTR);
    if (r < 0) return -1;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 1;
}

JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_terminal_NativePtyBridge_nativeKillProcessGroup(
        JNIEnv *env,
        jobject thiz,
        jint pid,
        jint sig) {
    (void) env;
    (void) thiz;
    if (pid <= 0) return -1;
    int rc = kill((pid_t) (-pid), sig);
    if (rc != 0) {
        rc = kill((pid_t) pid, sig);
    }
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_terminal_NativePtyBridge_nativeSetWindowSize(
        JNIEnv *env,
        jobject thiz,
        jint masterFd,
        jint rows,
        jint cols) {
    (void) env;
    (void) thiz;
    if (masterFd < 0) return -1;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) (rows > 0 ? rows : 32);
    ws.ws_col = (unsigned short) (cols > 0 ? cols : 100);
    return ioctl(masterFd, TIOCSWINSZ, &ws);
}
