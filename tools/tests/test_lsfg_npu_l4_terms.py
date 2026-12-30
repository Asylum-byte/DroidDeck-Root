"""LSFG 4's linear passes when a shader reads one pixel through positions that are written differently: the weights add up."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

NPU = Path(__file__).resolve().parents[2] / 'app/src/main/cpp/framegen/lsfg/npu'
LINKED = ('lsfg_npu_params_fit.c', 'lsfg_npu_params_model.c', 'lsfg_npu_params_pack.c')

HARNESS = r'''
#include "lsfg_npu_params_l4.c"
#include "lsfg_npu_params_spv.c"

#include <stdio.h>

static pass p;
static linear want, got;
static char why[200];
static lnp_err err = {why, sizeof why};
static int failed;
#define CHECK(c) do { if (!(c)) { printf("line %d, shader %d: %s (%s)\n", __LINE__, shader, #c, why); failed++; } } while (0)

static int number(double v) { return mk_const(&p.s, DT_F32, v, 0, 0); }
static int sum(int a, int b) { return a < 0 ? b : bin(&p.s, OP_ADD, a, b, DT_F32); }
static int leaf(int op, int dt, int64_t a, int64_t b) {
    lnp_node n;
    memset(&n, 0, sizeof n);
    n.op = (uint8_t)op; n.dt = (uint8_t)dt; n.iv[0] = a; n.iv[1] = b;
    return mk(&p.s, n);
}

typedef struct { int img, ch, dx, dy, mul, ref, clamp; } spot;
/* way 0: the distance as the sample's own offset; 1: in the position; 2: in the position, as two sums */
static int sample(spot q, int way) {
    lnp_node n;
    memset(&n, 0, sizeof n);
    n.op = OP_SAMPLE; n.dt = DT_F32; n.na = 2;
    for (int ax = 0; ax < 2; ax++) {
        const int d = ax ? q.dy : q.dx, pixel = mk_op(&p.s, OP_U2F, DT_F32, 1, leaf(OP_GID, DT_U32, ax, 0), 0, 0);
        const int size = leaf(OP_SIZE, DT_U32, q.ref >= 100 ? p.out[q.ref - 100] : p.in[q.ref], ax);
        int at = bin(&p.s, OP_MUL, pixel, number(q.mul), DT_F32);
        at = way == 2 ? sum(sum(at, number(d - 0.5)), number(1)) : sum(at, number(way ? d + 0.5 : 0.5));
        n.a[ax] = bin(&p.s, OP_DIV, at, mk_op(&p.s, OP_U2F, DT_F32, 1, size, 0, 0), DT_F32);
        n.iv[3 + ax] = way ? 0 : d;
    }
    n.iv[0] = p.in[q.img]; n.iv[1] = q.clamp ? p.clamp : p.border; n.iv[2] = q.ch;
    return mk(&p.s, n);
}
static int times(int x, double c) { return bin(&p.s, OP_MUL, x, number(c), DT_F32); }

typedef struct { spot at; int n; double c[3]; } reads;     /* one pixel, read n times, each time written differently */
static int add_reads(int to, const reads* r, double sign) {
    for (int k = 0; k < r->n; k++) to = sum(to, times(sample(r->at, k ? 3 - k : 0), sign * r->c[k]));
    return to;
}

static const form* form_of(int id) {
    for (int k = 0; k < L4_NCONV; k++) if (FORM[k].id == id) return &FORM[k];
    return NULL;
}

/* A pass of the shader's form: every output reads one pixel of its own, and output 0 reads r too. 431's mask has mask's reads. */
static int run(int id, const reads* r, const reads* mask, int nmask, linear* L) {
    const form* f = form_of(id);
    const int first = id == 418 || id == 420 ? 2 : 0, nwin = (f->cin + 3) / 4;
    const int one = id == 426 || id == 431, images = id == 426 ? 2 : id == 431 ? 1 : (f->cout + 3) / 4;
    memset(&p, 0, sizeof p);
    p.e = &err; why[0] = 0;
    p.nin = first + nwin + (id == 428 || id == 410 || id == 415 ? 1 : id == 426 ? 2 : 0);
    p.nout = images + (id == 431);
    p.border = 90; p.clamp = 91;
    for (int i = 0; i < p.nin; i++) p.in[i] = 10 + i;
    for (int i = 0; i < p.nout; i++) p.out[i] = 40 + i;
    const int yes = mk_const(&p.s, DT_B, 0, 1, 1);
    for (int i = 0; i < images; i++) {
        lnp_store* st = &p.s.store[p.s.nstore++];
        st->image = p.out[i + (id == 431)];
        st->x = leaf(OP_GID, DT_U32, 0, 0); st->y = leaf(OP_GID, DT_U32, 1, 0); st->guard = yes;
        st->nval = one ? 1 : f->cout < 4 ? f->cout : 4;
        for (int c = 0; c < st->nval; c++) {
            const int o = one ? i : 4 * i + c;
            const reads own = {{first + o % nwin, o % f->cin % 4, 0, -1, f->mul, id == 431 ? 100 : first, 0}, 1, {0.25}};
            const reads past = {{o / 4, o % 4, 0, 0, 1, 2, 0}, 1, {1}};        /* 418 */
            const reads coarse = {{id == 426 ? 2 + o : 4, id == 426 ? 0 : o, 0, 0, 1, 0, 1}, 1, {id == 426 ? 0.5 : 2}};
            int v = add_reads(number(0.125), &own, 1);
            if (id == 418 && o) v = add_reads(v, &past, 1);
            if ((id == 410 || id == 415 || id == 426) && o) v = add_reads(v, &coarse, 1);
            if (!o) v = add_reads(v, r, 1);
            st->val[c] = f->unit ? v : mk_op(&p.s, OP_CLAMP, DT_F32, 3, v, number(0), number(1));
        }
    }
    if (id == 431) {
        const reads own = {{0, 0, 0, -1, 1, 100, 0}, 1, {0.25}};
        int v = add_reads(number(-0.125), &own, -1);
        for (int k = 0; k < nmask; k++) v = add_reads(v, &mask[k], -1);
        lnp_store* st = &p.s.store[p.s.nstore++];
        *st = p.s.store[0];
        st->image = p.out[0];
        st->val[0] = bin(&p.s, OP_DIV, number(1), sum(number(1), un(&p.s, OP_EXP, v, DT_F32)), DT_F32);
    }
    p.s.poly = malloc((size_t)p.s.nnode * sizeof *p.s.poly);
    for (int i = 0; i < p.s.nnode; i++) p.s.poly[i].n = -1;
    const int rc = read_linear(&p, f, L);
    close_pass(&p);
    return rc;
}

int main(void) {
    /* the window of every pass, and what some passes read beside it */
    static const struct { int id; spot at; double total; } SLOT[] = {
        {416, {0, 1, 1, 0, 2, 0, 0}, 3},  {417, {1, 2, 1, 1, 1, 0, 0}, 3},  {407, {3, 3, -1, 1, 1, 0, 0}, 3}, {431, {1, 3, 1, 0, 1, 100, 0}, 3},
        {418, {0, 0, 0, 0, 1, 2, 0}, 1},  {420, {1, 3, 0, 0, 2, 0, 0}, 3},  {428, {2, 0, -1, 1, 2, 0, 0}, 3}, {410, {4, 0, 0, 0, 1, 0, 1}, 2},
        {415, {4, 0, 0, 0, 1, 0, 1}, 2},  {426, {2, 0, 0, 0, 1, 0, 1}, 0.5},
    };
    for (size_t k = 0; k < sizeof SLOT / sizeof *SLOT; k++) {
        const int shader = SLOT[k].id;
        const double c = SLOT[k].total;
        const reads once = {SLOT[k].at, 1, {c}}, twice = {SLOT[k].at, 2, {c / 4, 3 * c / 4}}, thrice = {SLOT[k].at, 3, {c / 2, c, -c / 2}};
        CHECK(run(shader, &once, &once, 1, &want) == 0);
        double all = 0;
        for (size_t i = 0; i < sizeof want / sizeof(double); i++) all += ((const double*)&want)[i];
        CHECK(all > 0);
        CHECK(run(shader, &twice, &twice, 1, &got) == 0 && !memcmp(&want, &got, sizeof got));
        CHECK(run(shader, &thrice, &thrice, 1, &got) == 0 && !memcmp(&want, &got, sizeof got));
    }
    /* what is refused stays refused: 418's earlier value counted twice, or not whole */
    int shader = 418;
    const spot past = {0, 0, 0, 0, 1, 2, 0};
    const reads two = {past, 2, {1, 1}}, half = {past, 1, {0.5}}, none = {past, 0, {0}};
    CHECK(run(418, &two, NULL, 0, &got) == ESH);
    CHECK(run(418, &half, NULL, 0, &got) == ESH);
    CHECK(run(418, &none, NULL, 0, &got) == ESH);
    /* 431: a mask with other weights than the state's, also where as many are read */
    shader = 431;
    const spot at = {1, 3, 1, 0, 1, 100, 0};
    const reads state = {at, 1, {3}}, less = {at, 1, {2}}, both = {at, 2, {3, 3}}, other = {{1, 2, 1, 0, 1, 100, 0}, 1, {3}};
    const reads extra[2] = {state, other};
    CHECK(run(431, &state, &less, 1, &got) == ESH);
    CHECK(run(431, &state, &both, 1, &got) == ESH);
    CHECK(run(431, &state, &other, 1, &got) == ESH);
    CHECK(run(431, &state, extra, 2, &got) == ESH);
    CHECK(run(431, &state, NULL, 0, &got) == ESH);
    printf("%d failed\n", failed);
    return failed != 0;
}
'''


@unittest.skipUnless(sys.platform.startswith('linux'), 'needs a Linux host compiler')
class LsfgNpuL4TermsTest(unittest.TestCase):
    def test_reads_of_one_pixel_add_up_and_other_forms_stay_refused(self):
        compiler = shutil.which(os.environ.get('CC', 'cc'))
        if compiler is None:
            self.skipTest('A host C compiler is required')
        with tempfile.TemporaryDirectory(prefix='droiddeck-lsfg-npu-terms-') as tmp:
            source, exe = Path(tmp) / 'terms.c', Path(tmp) / 'terms'
            source.write_text(HARNESS)
            build = subprocess.run([compiler, '-std=gnu11', '-ffp-contract=off', '-I', str(NPU), str(source)] +
                                   [str(NPU / name) for name in LINKED] + ['-o', str(exe), '-lm'],
                                   capture_output=True, text=True)
            self.assertEqual(0, build.returncode, build.stderr)
            run = subprocess.run([str(exe)], capture_output=True, text=True, timeout=30)
            self.assertEqual(0, run.returncode, run.stdout + run.stderr)


if __name__ == '__main__':
    unittest.main()
