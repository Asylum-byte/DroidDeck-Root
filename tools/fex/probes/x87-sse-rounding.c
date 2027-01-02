/* x86-64 Linux: gcc -O1 -static -o x87-sse-rounding x87-sse-rounding.c
 * x87 must round by FCW and SSE by MXCSR, whichever was written last. Every line must say PASS, as on real x86,
 * with FEX_X87REDUCEDPRECISION=1 and =0. With FEX_JITFEATURES=enablex87pc pass "pc" to check single precision too. */
#include <stdint.h>
#include <stdio.h>
#include <string.h>

static int fails;

static void check(const char *name, int fcw_rc, int mxcsr_rc, uint64_t got, uint64_t want) {
  if (got == want) return;
  printf("FAIL %s fcw_rc=%d mxcsr_rc=%d got %016llx want %016llx\n", name, fcw_rc, mxcsr_rc,
         (unsigned long long)got, (unsigned long long)want);
  fails++;
}

static uint64_t bits(double d) {
  uint64_t u;
  memcpy(&u, &d, sizeof(u));
  return u;
}

int main(int argc, char **argv) {
  const int pc = argc > 1 && !strcmp(argv[1], "pc");
  /* Indexed by rounding mode: nearest, down, up, toward zero. */
  const uint64_t third[4] = {0xbfd5555555555555ULL, 0xbfd5555555555556ULL, 0xbfd5555555555555ULL, 0xbfd5555555555555ULL};
  const uint32_t narrow[4] = {0xbeaaaaabU, 0xbeaaaaabU, 0xbeaaaaaaU, 0xbeaaaaaaU};
  const uint64_t single[4] = {0xbfd5555560000000ULL, 0xbfd5555560000000ULL, 0xbfd5555540000000ULL, 0xbfd5555540000000ULL};
  const int64_t integer[4] = {-2, -3, -2, -2};
  const uint64_t wide[4] = {0x4340000000000000ULL, 0x4340000000000000ULL, 0x4340000000000001ULL, 0x4340000000000000ULL};
  volatile double minus_one = -1.0, three = 3.0, half = -2.5;
  volatile int64_t big = (1LL << 53) + 1;

  for (int f = 0; f < 4; f++) {
    for (int m = 0; m < 4; m++) {
      uint16_t fcw = 0x027f | (f << 10);
      uint32_t mxcsr = 0x1f80 | (m << 13);
      double quotient, sse, rounded, loaded, reduced;
      float stored;
      int64_t converted64;
      int32_t converted32;

      __asm__ volatile("ldmxcsr %0\n\tfldcw %1" : : "m"(mxcsr), "m"(fcw));
      __asm__ volatile("fldl %1\n\tfdivl %2\n\tfstpl %0" : "=m"(quotient) : "m"(minus_one), "m"(three));
      sse = minus_one;
      __asm__ volatile("divsd %1, %0" : "+x"(sse) : "x"(three));
      /* The quotient rounded to nearest is the same input for every mode. */
      double exact = -0x1.5555555555555p-2;
      __asm__ volatile("fldl %1\n\tfstps %0" : "=m"(stored) : "m"(exact));
      __asm__ volatile("fldl %1\n\tfrndint\n\tfstpl %0" : "=m"(rounded) : "m"(half));
      __asm__ volatile("fldl %1\n\tfistpll %0" : "=m"(converted64) : "m"(half));
      __asm__ volatile("fldl %1\n\tfistpl %0" : "=m"(converted32) : "m"(half));
      __asm__ volatile("fildll %1\n\tfstpl %0" : "=m"(loaded) : "m"(big));

      uint32_t narrowed;
      memcpy(&narrowed, &stored, sizeof(narrowed));
      check("x87 divide", f, m, bits(quotient), third[f]);
      check("sse divide", f, m, bits(sse), third[m]);
      check("fst m32", f, m, narrowed, narrow[f]);
      check("frndint", f, m, bits(rounded), bits((double)integer[f]));
      check("fistp m64", f, m, (uint64_t)converted64, (uint64_t)integer[f]);
      check("fistp m32", f, m, (uint64_t)(int64_t)converted32, (uint64_t)integer[f]);
      check("fild m64", f, m, bits(loaded), wide[f]);

      if (pc) {
        uint16_t fcw32 = 0x007f | (f << 10);
        __asm__ volatile("fldcw %0" : : "m"(fcw32));
        __asm__ volatile("fldl %1\n\tfdivl %2\n\tfstpl %0" : "=m"(reduced) : "m"(minus_one), "m"(three));
        check("x87 single divide", f, m, bits(reduced), single[f]);
      }
    }
  }
  const uint16_t fcw = 0x037f;
  const uint32_t mxcsr = 0x1f80;
  __asm__ volatile("ldmxcsr %0\n\tfldcw %1" : : "m"(mxcsr), "m"(fcw));
  printf("%s x87 and SSE rounding, %d failures\n", fails ? "FAIL" : "PASS", fails);
  return fails != 0;
}
