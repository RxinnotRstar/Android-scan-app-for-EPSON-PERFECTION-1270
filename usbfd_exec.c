/* Runs inside proot as App uid. Receives UsbManager fd via SCM_RIGHTS and execs scanimage. */
#include <sys/socket.h>
#include <sys/un.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>

int main(int argc, char **argv) {
    if (argc < 3) { fprintf(stderr, "usbfd_exec: usage <abstract_sock> <cmd> [args...]\n"); return 2; }
    int s = socket(AF_UNIX, SOCK_STREAM, 0);
    if (s < 0) { perror("usbfd_exec socket"); return 3; }
    struct sockaddr_un sa;
    memset(&sa, 0, sizeof sa);
    sa.sun_family = AF_UNIX;
    size_t nlen = strlen(argv[1]);
    if (nlen > sizeof(sa.sun_path) - 2) nlen = sizeof(sa.sun_path) - 2;
    sa.sun_path[0] = '\0';
    memcpy(sa.sun_path + 1, argv[1], nlen);
    socklen_t slen = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + 1 + nlen);
    if (connect(s, (struct sockaddr *)&sa, slen) != 0) { perror("usbfd_exec connect"); return 4; }

    char buf[64];
    struct iovec iov = { buf, sizeof(buf) };
    char cbuf[CMSG_SPACE(sizeof(int))];
    memset(cbuf, 0, sizeof cbuf);
    struct msghdr mh;
    memset(&mh, 0, sizeof mh);
    mh.msg_iov = &iov; mh.msg_iovlen = 1;
    mh.msg_control = cbuf; mh.msg_controllen = sizeof cbuf;
    ssize_t r = recvmsg(s, &mh, 0);
    int gotfd = -1;
    if (r > 0) {
        for (struct cmsghdr *c = CMSG_FIRSTHDR(&mh); c; c = CMSG_NXTHDR(&mh, c)) {
            if (c->cmsg_level == SOL_SOCKET && c->cmsg_type == SCM_RIGHTS && c->cmsg_len >= CMSG_LEN(sizeof(int))) {
                memcpy(&gotfd, CMSG_DATA(c), sizeof(int));
                break;
            }
        }
    }
    close(s);
    if (gotfd < 0) { fprintf(stderr, "usbfd_exec recvmsg failed r=%zd\n", r); return 5; }
    fcntl(gotfd, F_SETFD, 0);
    fprintf(stderr, "usbfd_exec: received USB fd=%d flags=%d -> SNAPSCAN_USB_FD=%d\n",
            gotfd, fcntl(gotfd, F_GETFL), gotfd);
    fflush(stderr);
    setenv("SNAPSCAN_USB_FD", ({ static char num[16]; snprintf(num, sizeof num, "%d", gotfd); num; }), 1);
    execv(argv[2], argv + 2);
    perror("usbfd_exec execv");
    return 6;
}
