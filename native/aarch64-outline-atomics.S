// Minimal ARMv8-A out-of-line atomic helpers expected by LLVM's outline-atomics
// libcalls. Kotlin/Native's Linux ARM64 GCC 8.3 sysroot predates these symbols,
// so the build compiles this file for aarch64-linux-gnu and links it in.
    .text
    .globl __aarch64_cas8_acq_rel
    .type __aarch64_cas8_acq_rel, %function
__aarch64_cas8_acq_rel:
    // x0 = expected, x1 = desired, x2 = pointer; returns old value in x0.
1:
    ldaxr x3, [x2]
    cmp x3, x0
    b.ne 2f
    stlxr w4, x1, [x2]
    cbnz w4, 1b
2:
    mov x0, x3
    ret
    .size __aarch64_cas8_acq_rel, .-__aarch64_cas8_acq_rel

    .globl __aarch64_ldadd4_acq_rel
    .type __aarch64_ldadd4_acq_rel, %function
__aarch64_ldadd4_acq_rel:
    // w0 = addend, x1 = pointer; returns old 32-bit value in w0.
    mov w3, w0
1:
    ldaxr w2, [x1]
    add w4, w2, w3
    stlxr w5, w4, [x1]
    cbnz w5, 1b
    mov w0, w2
    ret
    .size __aarch64_ldadd4_acq_rel, .-__aarch64_ldadd4_acq_rel
