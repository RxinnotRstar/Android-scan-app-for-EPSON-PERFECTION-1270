/* Minimal zero-libc process-group wrapper: setpgid(0,0) then execve(argv[1]). */
static inline long syscall3(long n, long a, long b, long c) {
    register long x8 __asm__("x8") = n;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory");
    return x0;
}
void entry(long *sp) {
    long argc = sp[0];
    char **argv = (char **)(sp + 1);
    char **envp = argv + argc + 1;
    syscall3(154, 0, 0, 0); /* __NR_setpgid(0, 0) */
    if (argc >= 2) syscall3(221, (long)argv[1], (long)(argv + 1), (long)envp); /* __NR_execve */
    syscall3(94, 127, 0, 0); /* __NR_exit_group(127) */
}
__asm__(".global _start\n_start:\n mov x0, sp\n b entry\n");
