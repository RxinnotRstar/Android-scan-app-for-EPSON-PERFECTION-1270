#include <jni.h>
#include <sys/socket.h>
#include <string.h>

static int get_fd_from_obj(JNIEnv *env, jobject obj) {
    jclass cls = (*env)->GetObjectClass(env, obj);
    jfieldID fid = (*env)->GetFieldID(env, cls, "descriptor", "I");
    if (fid == NULL) {
        (*env)->ExceptionClear(env);
        fid = (*env)->GetFieldID(env, cls, "fd", "I");
    }
    return fid != NULL ? (*env)->GetIntField(env, obj, fid) : -1;
}

JNIEXPORT jboolean JNICALL Java_com_rxinns_epson1270_UsbFdServer_nativeSendFd(
        JNIEnv *env, jclass cls, jobject sockFdObj, jint usbFd) {
    int sfd = get_fd_from_obj(env, sockFdObj);
    if (sfd < 0) return JNI_FALSE;
    char payload[1] = {'1'};
    struct iovec iov = { payload, sizeof(payload) };
    char cbuf[CMSG_SPACE(sizeof(int))];
    memset(cbuf, 0, sizeof(cbuf));
    struct msghdr mh;
    memset(&mh, 0, sizeof(mh));
    mh.msg_iov = &iov;
    mh.msg_iovlen = 1;
    mh.msg_control = cbuf;
    mh.msg_controllen = sizeof(cbuf);
    struct cmsghdr *c = CMSG_FIRSTHDR(&mh);
    c->cmsg_level = SOL_SOCKET;
    c->cmsg_type = SCM_RIGHTS;
    c->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(c), &usbFd, sizeof(int));
    ssize_t r = sendmsg(sfd, &mh, 0);
    return r == (ssize_t)sizeof(payload) ? JNI_TRUE : JNI_FALSE;
}

#include <signal.h>
#include <sys/ioctl.h>
#include <sys/types.h>

JNIEXPORT jint JNICALL Java_com_rxinns_epson1270_NativeOps_processPid(
        JNIEnv *env, jclass cls, jobject procObj) {
    if (procObj == NULL) return -1;
    jclass c = (*env)->GetObjectClass(env, procObj);
    jfieldID f = (*env)->GetFieldID(env, c, "pid", "I");
    if (f == NULL) { (*env)->ExceptionClear(env); return -1; }
    return (*env)->GetIntField(env, procObj, f);
}

JNIEXPORT jboolean JNICALL Java_com_rxinns_epson1270_NativeOps_killGroup(
        JNIEnv *env, jclass cls, jint pgid, jint sig) {
    if (pgid <= 1) return JNI_FALSE;
    return kill(-pgid, sig) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_rxinns_epson1270_NativeOps_usbResetFd(
        JNIEnv *env, jclass cls, jint fd) {
    if (fd < 0) return -999;
    /* USBDEVFS_RESET on Linux = _IO('U', 20) = 0x5514 */
    int r = ioctl(fd, 0x5514UL, 0);
    return r == 0 ? 0 : -1;
}
