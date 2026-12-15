#include <stdio.h>
#include <stdlib.h>
#include "projection.h"
#include "reference.h"

#include "resolution.h"
#define flex_resolution_tier candidate_tier
#include "trial/resolution.h"
#undef flex_resolution_tier

static int tiers(void) {
    int count = 0;
    for (int size = 64; size <= 16384; size *= 2) {
        int mid = (size * 181 + 64) / 128;
        int edges[] = {size, mid};
        int caps[] = {0, 32, 64, size - 1, size, size + 1, mid - 1, mid, mid + 1, 32768};
        for (size_t e = 0; e < sizeof edges / sizeof *edges; ++e) {
            float edge = (float)edges[e];
            float samples[] = {nextafterf(edge, -INFINITY), edge, nextafterf(edge, INFINITY)};
            for (size_t i = 0; i < sizeof samples / sizeof *samples; ++i) {
                for (size_t j = 0; j < sizeof caps / sizeof *caps; ++j) {
                    int expected = flex_resolution_tier(samples[i], caps[j]);
                    int actual = candidate_tier(samples[i], caps[j]);
                    if (actual != expected) {
                        fprintf(stderr, "tier pixels=%.9g cap=%d original=%d generated=%d\n",
                                samples[i], caps[j], expected, actual);
                        return 1;
                    }
                    ++count;
                }
            }
        }
    }
    printf("%d tier comparisons identical\n", count);
    return 0;
}

#include "endpoint.h"
#define flex_transition_update candidate_transition
#include "transition.h"
#undef flex_transition_update

static int transitions(void) {
    const double steps[] = {0, 1.125, 33.333333, -2, 50, 120, 199.999, 200, 235};
    for (int start = -1; start <= 1; ++start) {
        struct flex_endpoint a = {0}, b = {0};
        double now = 10000.0;
        for (int i = 0; i < 4096; ++i) {
            int target = i == 0 ? start : ((i / 7 + i / 13) % 3) - 1;
            now += steps[i % 9];
            float x = flex_transition_update(&a, target, now);
            float y = candidate_transition(&b, target, now);
            if (!isfinite(y) || x != y || a.progress != b.progress || a.target != b.target ||
                a.initialized != b.initialized || a.last_ms != b.last_ms) {
                fprintf(stderr, "transition start=%d event=%d expected %.9g got %.9g\n", start, i, x, y);
                return 1;
            }
        }
    }
    puts("12288 endpoint transitions identical");
    return 0;
}

static int rays(void) {
    const float stock[] = {-1.15f, 1.3f, -0.68f, 0.72f};
    const double pi = 3.141592653589793;
    double worst = -1, wx = 0, wy = 0, wm = 0, wk = 0, wb = 0;
    for (int f = 0; f < 4; ++f) for (int k = 0; k <= 8; ++k)
    for (int j = -4; j <= 4; ++j) {
        double degrees = f == 0 ? 110 : f == 1 ? 180 : f == 2 ? 359.999 : 360;
        double m = degrees > 180 ? 1+(360-degrees)/180 : 2;
        double scale = 2*atan(tan(degrees*pi/720)/m);
        struct flex_hud_projection p = {m, k/8.0, scale, 1.6, j/4.0, stock};
        for (int u = -64; u <= 64; ++u) for (int v = -32; v <= 32; ++v) {
            double x = scale*u/64, y = pi*v/64;
            double a[3], b[3];
            reference_ray(x, y, &p, a);
            flex_projection_ray(x, y, &p, b);
            for (int axis = 0; axis < 3; ++axis) {
                double delta = fabs(a[axis]-b[axis]);
                if (!isfinite(delta)) return 1;
                if (delta > worst) {
                    worst = delta; wx = x; wy = y; wm = m; wk = p.k; wb = p.blend;
                }
            }
        }
    }
    printf("ray max %.17g at x=%.17g y=%.17g m=%.17g tilt=%g blend=%g\n", worst, wx, wy, wm, wk, wb);
    return worst > 1e-12;
}

static int panini(void) {
    double worst = -1, at_lon = 0, at_lat = 0;
    for (int i = -128; i <= 128; ++i) for (int j = -64; j <= 64; ++j) {
        double lon = i * (3.141592653589793 / 128), lat = j * (3.141592653589793 / 128);
        double px = 2.0*tan(lon*0.5), py = (1.0+px*px*0.25)*tan(lat);
        double a = 2.0*atan(px*0.5), b = atan2(py, 1.0+px*px*0.25);
        flex_vec2 plane = flex_panini_forward(lon, lat);
        flex_vec3 ray = flex_panini_inverse(plane);
        double diff[] = {plane.x-px, plane.y-py, ray.x-sin(a)*cos(b), ray.y-sin(b), ray.z-cos(a)*cos(b)};
        for (int k = 0; k < 5; ++k) {
            if (!isfinite(diff[k])) return 1;
            if (fabs(diff[k]) > worst) { worst = fabs(diff[k]); at_lon = lon; at_lat = lat; }
        }
    }
    printf("Panini max %.17g at lon=%.17g lat=%.17g\n", worst, at_lon, at_lat);
    return worst > 1e-14;
}

int main(void) {
    double worst = -1, at_y = 0, at_blend = 0;
    for (int i = -2048; i <= 2048; ++i) {
        double y = i * (3.141592653589793 / 2048);
        for (int j = -8; j <= 8; ++j) {
            double blend = j / 8.0;
            double lat = atan(sinh(y));
            if (blend > 0) lat += blend * (y - lat);
            double error = fabs(flex_latitude(y, blend) - lat);
            if (!isfinite(error)) return 1;
            if (error > worst) { worst = error; at_y = y; at_blend = blend; }
        }
    }
    printf("latitude max %.17g at y=%.17g blend=%g\n", worst, at_y, at_blend);
    return worst > 1e-15 || panini() || rays() || transitions() || tiers();
}
