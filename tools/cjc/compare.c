#include <stdio.h>
#include <stdlib.h>
#include "projection.h"
#include "reference.h"
#include "reference_inverse.h"
#include <string.h>

#include "resolution.h"
#define flex_resolution_tier reference_tier
#define flex_face_sizes reference_sizes
#include "reference_resolution.h"
#undef flex_face_sizes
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
                    int expected = reference_tier(samples[i], caps[j]);
                    int actual = flex_resolution_tier(samples[i], caps[j]);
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

static int face_sizes(void) {
    /* A double pitch multiplier rounds the front estimate up one tier. */
    int boundary[4];
    flex_face_sizes(boundary, 126, 0x1.a2e102p-1f, 1920, 1080, -2, 0, 0, 2048);
    if (boundary[FLEX_RES_FRONT] != 1448) {
        fprintf(stderr, "pitch precision: expected front=1448 got %d\n", boundary[FLEX_RES_FRONT]);
        return 1;
    }
    static const int views[][2] = {
        {600, 800}, {799, 800}, {800, 800}, {1024, 768}, {1200, 800},
        {1920, 1080}, {2400, 800}, {2401, 800}, {3840, 2160}, {600, 400}
    };
    static const float pitches[] = {-1.57079637f, -0.61f, 0, 0.39269908f, 0.93f, 1.57079637f};
    static const int caps[] = {32, 384, 512, 600, 1024, 2048};
    static const struct { float zoom, blend; int net; } modes[] = {
        {-2, 0, 0}, {-2, 1, 0}, {-2, -0.01f, 0}, {-2, 0.01f, 0},
        {-2, 0.99999994f, 0}, {-1, 0, 0}, {0.25f, 0, 0}, {-2, 0, 1}, {1, -1, 1}
    };
    int count = 0;
#define EACH(i, array) for (size_t i = 0; i < sizeof(array) / sizeof((array)[0]); ++i)
    for (int step = 1; step <= 24; ++step) {
        float edge = step * 15.0f;
        float angles[] = {nextafterf(edge, -INFINITY), edge, nextafterf(edge, INFINITY), edge - 7.5f};
        EACH(i, angles) EACH(j, pitches) EACH(k, views) EACH(m, modes) EACH(c, caps) {
            int width = views[k][0], height = views[k][1];
            int expected[4], actual[4] = {-1, -1, -1, -1};
            reference_sizes(expected, angles[i], pitches[j], width, height,
                            modes[m].zoom, modes[m].blend, modes[m].net, caps[c]);
            flex_face_sizes(actual, angles[i], pitches[j], width, height,
                            modes[m].zoom, modes[m].blend, modes[m].net, caps[c]);
            for (int group = 0; group < 4; ++group) {
                if (actual[group] != expected[group]) {
                    fprintf(stderr, "group=%d fov=%.9g pitch=%.9g %dx%d zoom=%g blend=%.9g "
                            "net=%d cap=%d original=%d generated=%d\n", group, angles[i],
                            pitches[j], width, height, modes[m].zoom, modes[m].blend,
                            modes[m].net, caps[c], expected[group], actual[group]);
                    return 1;
                }
                ++count;
            }
        }
    }
    printf("%d face sizes identical\n", count);
    return 0;
}

#include "reference_aim.h"
#define similarity generated_similarity
#include "generated_aim.h"
#undef similarity

static int aim_trials(void) {
    int count = 0;
    for (int i = -32; i <= 32; ++i)
    for (int j = -32; j <= 32; ++j) {
        float x = i * 0.1f, y = j * 0.1f;
        Rotation a = {sinf(x), 0, 0, cosf(x)};
        Rotation b = {0.6f*sinf(y), 0.8f*sinf(y), 0, cosf(y)};
        // Cycle the axes to exercise every component of the dot product.
        for (int axis = 0; axis < 3; ++axis) {
            if (similarity(a, b) != generated_similarity(a, b)) {
                fprintf(stderr, "rotation mismatch i=%d j=%d axis=%d\n", i, j, axis);
                return 1;
            }
            float ax = a.x, bx = b.x;
            a.x = a.y; a.y = a.z; a.z = ax;
            b.x = b.y; b.y = b.z; b.z = bx;
            ++count;
        }
    }
    printf("%d rotation similarities identical\n", count);
    return 0;
}

#include "zoom.h"
#define flex_center_slope reference_center
#define flex_front_zoom_weight reference_weight
#define flex_zoom_slope reference_slope
#define flex_quintic_ease reference_ease
#define flex_zoom_update reference_update
#include "reference_zoom.h"
#undef flex_zoom_update
#undef flex_quintic_ease
#undef flex_zoom_slope
#undef flex_front_zoom_weight
#undef flex_center_slope

static int zoom_trials(void) {
    const float fovs[] = {19, 20, 75, 179, 180, 181, 270, 359, 360, 361};
    const float settings[] = {-2, -1, -0.25f, 0, 0.5f, 1};
    /* Release, finish, release again, re-enter mid-return, then rewind time. */
    const double times[] = {0, 5, 10, 11, 60, 109.999, 110, 120, 130, 140, 160, 170, 180, 179};
    int count = 0;
    for (size_t i = 0; i < sizeof fovs / sizeof *fovs; ++i)
    for (size_t j = 0; j < sizeof settings / sizeof *settings; ++j)
    for (int k = -4; k <= 4; ++k)
    for (int ease = 0; ease <= 1; ++ease) {
        float target = fovs[i], z = settings[j], pitch = k * 0.4f;
        float center = flex_center_slope(target, pitch, z, k * 0.25f, 0.65f);
        if (center != reference_center(target, pitch, z, k * 0.25f, 0.65f) ||
            flex_zoom_slope(target, pitch, z) != reference_slope(target, pitch, z) ||
            flex_front_zoom_weight(0.65f, center) != reference_weight(0.65f, center)) {
            fprintf(stderr, "zoom math target=%g pitch=%g zoom=%g\n", target, pitch, z);
            return 1;
        }
        struct flex_zoom_return a = {0}, b = {0};
        if (target < 20 || target > 360) a.scoped = b.scoped = a.returning = b.returning = 1;
        for (size_t f = 0; f < sizeof times / sizeof *times; ++f) {
            int scoped = f == 1 || f == 8 || f == 11;
            float perspective = 12.5f + i * 7;
            float x = reference_update(&a, scoped, target, perspective, pitch, z, times[f], 100, ease);
            float y = flex_zoom_update(&b, scoped, target, perspective, pitch, z, times[f], 100, ease);
            if (x != y || a.initial != b.initial || a.started != b.started ||
                a.scoped != b.scoped || a.returning != b.returning ||
                a.scoped_perspective != b.scoped_perspective) {
                fprintf(stderr, "zoom target=%g pitch=%g zoom=%g frame=%zu expected=%a got=%a\n",
                        target, pitch, z, f, x, y);
                return 1;
            }
            ++count;
        }
    }
    printf("%d zoom updates identical\n", count);
    return 0;
}

#include "spring.h"

static int spring_steps(void) {
    struct flex_spring s = {0, 0, 0};
    float current = 120, velocity = 0;
    const float dt[] = {0, 8, 16, 33, 100, 250};
    for (int key = 0; key < 64; ++key) {
        int direction = key%7 < 4 ? 1 : -1;
        float from = s.active ? s.goal : current;
        float goal = key%17 == 0 ? 120 : fminf(360, fmaxf(120, from + direction*15));
        flex_step_fov(&s, current, 120, direction, key%17 == 0);
        if (s.goal != goal || !s.active || s.velocity != velocity) return 1;
        for (int i = 0; i < 64 && s.active; ++i) {
            float ms = dt[(i+key)%6];
            float d = current-goal, t = fminf(ms,100)*.016f, decay = expf(-t);
            float next = (d+(velocity+d)*t)*decay;
            velocity = (velocity-(velocity+d)*t)*decay;
            int done = fabsf(next)<.001f && fabsf(velocity)<.001f;
            if (done) velocity = 0;
            current = flex_advance_spring(&s, current, ms);
            if (current != (done ? goal : goal+next) || s.active != !done ||
                s.velocity != velocity) return 1;
            if (key%3 && i == 1) break; // Retarget while moving.
        }
    }
    if (flex_manual_zoom(-2,270) != -.5f || flex_manual_zoom(.25f,270) != .25f) return 1;
    struct flex_spring zoom = {0, 0, 0};
    for (int i = 1; i <= 32; ++i) {
        flex_step_zoom(&zoom, -.5f, -1);
        if (!zoom.active || zoom.goal != fminf(1, -.5f+i*.125f)) return 1;
    }
    puts("Unity and Unreal spring steps identical");
    return 0;
}

#include "endpoint.h"
#define flex_transition_update reference_transition
#define flex_endpoint_update reference_endpoint
#define flex_lower_blend_weight reference_lower
#define flex_panorama_morphing reference_morphing
#include "reference_endpoint.h"
#undef flex_panorama_morphing
#undef flex_lower_blend_weight
#undef flex_endpoint_update
#undef flex_transition_update

static int transitions(void) {
    const double steps[] = {0, 1.125, 33.333333, -2, 50, 120, 199.999, 200, 235};
    for (int start = -1; start <= 1; ++start) {
        struct flex_endpoint a = {0}, b = {0};
        double now = 10000.0;
        for (int i = 0; i < 4096; ++i) {
            int target = i == 0 ? start : ((i / 7 + i / 13) % 3) - 1;
            now += steps[i % 9];
            float x = reference_transition(&a, target, now);
            float y = flex_transition_update(&b, target, now);
            if (!isfinite(y) || x != y || a.progress != b.progress || a.target != b.target ||
                a.initialized != b.initialized || a.last_ms != b.last_ms) {
                fprintf(stderr, "transition start=%d event=%d expected %.9g got %.9g\n", start, i, x, y);
                return 1;
            }
        }
    }
    struct flex_endpoint a = {0}, b = {0};
    for (int i = 0; i < 4096; ++i) {
        float selected = i % 5 < 3 ? 360.0f : nextafterf(360.0f, 0.0f);
        double now = i * 37.5;
        float x = reference_endpoint(&a, selected, now);
        float y = flex_endpoint_update(&b, selected, now);
        float blend = (i % 33 - 16) / 8.0f;
        if (x != y || a.progress != b.progress || a.target != b.target ||
            a.initialized != b.initialized || a.last_ms != b.last_ms ||
            reference_lower(blend) != flex_lower_blend_weight(blend) ||
            reference_morphing(selected, blend) != flex_panorama_morphing(selected, blend)) {
            fprintf(stderr, "endpoint helper mismatch at event %d\n", i);
            return 1;
        }
    }
    puts("12288 transitions and 4096 endpoint helper comparisons identical");
    return 0;
}

/* Compare the actual HUD and expanded glare entry points. Sentinel outputs
 * also catch changes to writes on failed projections. */
static int inverse(void) {
    const double cameras[][2] = {{90,-1},{105,-0.75},{110,-0.1},{90,0},{180,0},
                                 {270,0},{359.99,0},{360,0.25},{360,0.99},{360,1}};
    const double pitches[] = {0,0.6,-1.1,1.5707963267948966};
    const double aspects[] = {1,4./3,16./9,2.5};
    const double directions[][3] = {
        {0,0,0},{0,0,1e-13},{0,0,1},{0,0,-1},{1e-6,0,-1},{-1e-6,0,-1},
        {1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0.85,0.12,1},{-0.99,0.5,1},
        {1.1,-0.72,1},{-1.3,0.74,1},{2.5,0.4,-0.3},{-0.7,-0.9,-1}
    };
    const float slopes[] = {-1.05f,0.95f,-0.55f,0.65f};
    int count=0, visible=0;
    EACH(i,cameras) EACH(j,pitches) EACH(k,aspects) EACH(d,directions) {
        const double *ray = directions[d];
        double x=ray[0], y=ray[1], z=ray[2], fov=cameras[i][0], blend=cameras[i][1];
        double pitch=pitches[j], aspect=aspects[k];
        const float *stock = blend < 0 ? slopes : NULL;
        for (int extent=1; extent<=2; ++extent) {
            double a[2]={-3,-4}, b[2]={-3,-4};
            int expected = reference_projection_screen_extent(x,y,z,fov,pitch,aspect,blend,stock,extent,a,a+1);
            int actual = flex_projection_screen_extent(x,y,z,fov,pitch,aspect,blend,stock,extent,b,b+1);
            if (expected != actual || memcmp(a,b,sizeof a)) {
                fprintf(stderr,"HUD mismatch fov=%g blend=%g pitch=%g aspect=%g ray=%zu extent=%d\n",
                        fov,blend,pitch,aspect,d,extent);
                return 1;
            }
            if (extent == 1) {
                double u=-3,v=-4;
                if (flex_projection_screen(x,y,z,fov,pitch,aspect,blend,stock,&u,&v) != expected ||
                    u!=a[0] || v!=a[1]) return 1;
            }
            visible += actual;
            ++count;
        }
    }
    printf("%d inverse projections identical (%d visible)\n",count,visible);
    return 0;
}

#undef EACH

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

#include "billboard.h"
#include "reference_billboard.h"
#include "guide.h"
#include "reference_guide.h"

static int guides(void) {
    if (flex_keep_stock_frame() != reference_keep_stock_frame()) return 1;
    const float angles[] = {-1,0,1,60,90,179.99f,180,230,360};
    int count = 0;
    for (size_t i=0; i<sizeof angles/sizeof *angles; ++i)
        for (size_t j=0; j<sizeof angles/sizeof *angles; ++j)
            for (int d=-100; d<=100; ++d) {
                float selected=angles[i], home=angles[j], delta=d*0.01f;
                if (flex_slider_step(selected,home,delta) != reference_slider_step(selected,home,delta))
                    return 1;
                ++count;
            }
    for (int ms=-50; ms<=300; ++ms)
        if (flex_guide_fade(ms) != reference_guide_fade(ms)) return 1;
    printf("%d slider and 351 fade comparisons identical\n",count);
    return 0;
}

static int boards(void) {
    const float right[] = {1,0,0}, up[] = {0,1,0};
    const float h[] = {-1,-0.7f,-1e-6f,0,0.999e-6f,1e-6f,1.001e-6f,0.6f,1};
    int count = 0;
    for (size_t i = 0; i < sizeof h / sizeof *h; ++i) {
        float v = sqrtf(1-h[i]*h[i]);
        for (int j = -16; j <= 16; ++j) {
            float s = sinf(j*0.25f), c = cosf(j*0.25f);
            for (int k = 0; k <= 32; ++k) {
                float x[] = {c,s*h[i],s*v}, y[] = {-s,c*h[i],c*v};
                float a[3], b[3];
                memcpy(a,x,sizeof x);
                memcpy(b,y,sizeof y);
                reference_board_blend(right,up,x,y,k/32.f);
                flex_board_blend(right,up,a,b,k/32.f);
                if (memcmp(x,a,sizeof x) || memcmp(y,b,sizeof y) ||
                    !(fabsf(flex_board_dot(a,a)-1) < 1e-5f && fabsf(flex_board_dot(b,b)-1) < 1e-5f &&
                      fabsf(flex_board_dot(a,b)) < 1e-5f)) {
                    fprintf(stderr,"board mismatch h=%g roll=%d weight=%d/32\n",h[i],j,k);
                    return 1;
                }
                ++count;
            }
        }
    }
    printf("%d billboard frames identical\n",count);
    return 0;
}

#include "coverage.h"
#include "reference_stock_fit.h"
#include "quake.h"
struct GraphNodePerspective { float near, far; };
static int captureDepthBits, captureActive, flexEnabled;
static float radialFogWeight, fogNear, fogFar;
static int flexfov_is_on(void) { return flexEnabled; }
#include "../../src/sm64/src/game/_cjc/fog.h"

static int check_mario_fog(void) {
    float m[4][4] = {{1,2,-1}, {-2,0,1}, {0,4,-3}, {7,-3,9}};
    for (int i=0; i<1024; ++i) {
        struct GraphNodePerspective planes = {1.f+i, 10000.f+2*i};
        captureDepthBits = (i&1) ? 24 : 16;
        flexEnabled = !(i&2);
        float expected = flexEnabled && captureDepthBits>=24 ?
            fminf(planes.near,fmaxf(8,planes.near/16)) : planes.near;
        if (flexfov_world_near(planes.near)!=expected) return 1;
        float n = flexEnabled ? planes.near : fogNear, f = flexEnabled ? planes.far : fogFar;
        flexfov_set_fog_planes(&planes);
        if (fogNear!=n || fogFar!=f) return 1;
        captureActive = i&4;
        radialFogWeight = (i%9)/8.f;
        float v[3]={i*.125f, -3.f, i*.25f}, eye[4]={1,2,3,4}, curve[2]={5,6}, z=7,w=8;
        flexfov_prepare_fog(m,v,i,-128,eye,curve,&z,&w);
        if (!captureActive) {
            if (eye[3] || eye[0]!=1 || eye[1]!=2 || eye[2]!=3 ||
                curve[0]!=5 || curve[1]!=6 || z!=7 || w!=8) return 1;
            continue;
        }
        float scale=(f+n)/(f-n), bias=-2*n*f/(f-n);
        if (eye[3]!=radialFogWeight || eye[0]!=v[0]+13 || eye[1]!=2*v[0]+4*v[2]-3 ||
            eye[2]!=-v[0]-3*v[2]+6 || w!=-eye[2] || z!=scale*w+bias ||
            curve[0]!=(scale*i-128)/255.f || curve[1]!=bias*i/255.f) return 1;
    }
    puts("1024 Mario fog cases passed");
    return 0;
}

#include "../../src/doom/flex/_cjc/angles.h"

static double doomSpriteAngle, doomSpritePitch;
#include "../../src/doom/flex/_cjc/sprite_edge.h"

// Original Doom edge calculation, using the independent inverse search.
static int reference_edge(const float eye[3], const struct flex_hud_projection *p, double *x, double *y) {
    if (p->k == 0 && p->blend == 0) {
        double yaw = atan2(eye[0], -eye[2]) * .5;
        *x = 2 * atan2(sin(yaw), p->m*cos(yaw));
        double c = cos(*x*.5), s = sin(*x*.5);
        double horizontal = fmax(1e-8, hypot(eye[0],eye[2]));
        *y = asinh(eye[1]*(c*c + p->m*p->m*s*s)/(horizontal*p->m));
        return 1;
    }
    double u, v;
    if (!reference_projection_screen_extent(eye[0], eye[1], -eye[2], doomSpriteAngle,
            doomSpritePitch, p->aspect, p->blend, p->stock, 4, &u, &v)) return 0;
    *x = (2*u-1)*p->scale;
    *y = (1-2*v)*p->scale/p->aspect;
    return 1;
}

static int check_doom_spans(void) {
    const float stock[] = {-1,1,-.75f,.75f};
    const double pi = acos(-1.0);
    const double angles[] = {70,150,210,360}, blends[] = {0,-.5,.5};
    int cases = 0, recovered[2] = {0}, rejected = 0;
    for (int a=0; a<4; ++a) for (int b=0; b<3; ++b) for (int tilt=0; tilt<2; ++tilt) {
        doomSpriteAngle = angles[a];
        doomSpritePitch = tilt*.4;
        double m = angles[a] > 180 ? 1+(360-angles[a])/180 : 2;
        double scale = angles[a] == 360 ? pi : 2*atan(tan(angles[a]*pi/720)/m);
        struct flex_hud_projection p = {m,doomSpritePitch/(pi/2),scale,4./3,blends[b],stock};
        for (int i=-3; i<=3; ++i) for (int j=-2; j<=2; ++j) {
            float base[] = {i*.7f,-3.f,j+.2f}, head[] = {i*.7f,.4f,j+.2f};
            double bx=0, by=0, hx=0, hy=0;
            int bottom = reference_edge(base,&p,&bx,&by), top = reference_edge(head,&p,&hx,&hy);
            int ok = bottom && top;
            if (bottom != top) {
                const float *from = bottom ? base : head, *to = bottom ? head : base;
                for (double t=.5; t>=1./1024; t*=.5) {
                    float point[3];
                    for (int k=0; k<3; ++k) point[k] = from[k]+t*(to[k]-from[k]);
                    double x, y;
                    if (!reference_edge(point,&p,&x,&y)) continue;
                    if (bottom) hy = by+(y-by)/t;
                    else { by = hy+(y-hy)/t; bx = hx+(x-hx)/t; }
                    ++recovered[!!bottom];
                    ok = 1;
                    break;
                }
            }
            struct doom_edge feet, crown;
            if (doom_sprite_span(base,head,&p,&feet,&crown) != ok ||
                (ok && (feet.x != bx || feet.y != by || crown.y != hy))) {
                fprintf(stderr,"Doom span angle=%g blend=%g pitch=%g i=%d j=%d\n",
                        angles[a],blends[b],doomSpritePitch,i,j);
                return 1;
            }
            rejected += !ok;
            ++cases;
        }
    }
    printf("%d Doom spans identical (%d bases and %d heads recovered, %d rejected)\n",
           cases,recovered[0],recovered[1],rejected);
    return !recovered[0] || !recovered[1] || !rejected;
}

static int check_doom_angles(void) {
    for (int face = 0; face < 6; ++face)
        for (int y = -360; y <= 360; y += 45)
            for (int p = -180; p <= 180; ++p) {
                double yaw = y, pitch = p * .5, roll = 0;
                struct doom_face_angles a = doom_face_view(face, yaw, pitch);
                switch (face) {
                    case 1: yaw -= 90; roll = -pitch; pitch = 0; break;
                    case 2: yaw += 180; pitch = -pitch; break;
                    case 3: yaw += 90; roll = pitch; pitch = 0; break;
                    case 4: pitch -= 90; break;
                    case 5: pitch += 90; break;
                }
                if (fabs(pitch) > 90) {
                    pitch = copysign(180, pitch) - pitch;
                    yaw += 180;
                    roll += 180;
                }
                if (a.yaw != yaw || a.pitch != pitch || a.roll != roll) return 1;
            }
    return 0;
}

static int check_quake_views(void) {
    const int axes[][3] = {{1,2,3},{2,-1,3},{-1,-2,3},{-2,1,3},{3,2,-1},{-3,2,1}};
    const float base[][3] = {{.25f,-.8f,.5f},{-.75f,.6f,.1f},{.2f,.4f,-.9f}};
    for (int face = -1; face <= 7; ++face) {
        float out[3][3] = {{0}};
        flex_quake_basis(face,base[0],base[1],base[2],out[0],out[1],out[2]);
        for (int i = 0; i < 3; ++i) {
            int n = face >= 0 && face < 6 ? axes[face][i] : 0;
            for (int j = 0; j < 3; ++j)
                if (out[i][j] != (n == 0 ? 0 : base[abs(n)-1][j] * (n < 0 ? -1 : 1))) return 1;
        }
    }
    for (int mask = 0; mask < 128; ++mask)
        for (int face = 0; face < 8; ++face)
            if (flex_quake_pass(mask,face) != (face == 7 || (mask & (1<<face)))) return 1;
    for (int side = 64; side <= 1024; ++side)
        if (flex_quake_fov(side) != (float)(atanf((float)side/(side-2))*360/3.141592653589793)) return 1;
    return 0;
}

typedef unsigned char byte;
#include "../../src/q2/flex/_cjc/palette.h"

static int check_palette(void) {
    byte palette[1024], pixels[271 * 7];
    unsigned rgba[256 * 5];
    for (int i = 0; i < 1024; ++i) palette[i] = (byte)(i * 31 + i / 4);
    for (int i = 0; i < 271 * 7; ++i) pixels[i] = (byte)i;
    for (int keyed = 0; keyed <= 1; ++keyed) {
        flex_convert(rgba, pixels, 271, palette, 7, 1, 256, 5, keyed);
        for (int i = 0; i < 256 * 5; ++i) {
            byte index = pixels[(5 - i / 256) * 271 + 7 + i % 256];
            const byte *c = palette + 4 * index;
            unsigned expected = keyed && index == 255 ? 0 :
                0xff000000u | ((unsigned)c[0] << 16) | ((unsigned)c[1] << 8) | c[2];
            if (rgba[i] != expected) return 1;
        }
    }
    return 0;
}

static int stock_fits(void) {
    const float zooms[] = {-2,-1,-0.5f,0,0.5f,1};
    const float homes[] = {0,60,90,110,180};
    int count = 0;
    for (size_t i=0; i<sizeof homes/sizeof *homes; ++i)
        for (int j=0; j<=3; ++j)
            for (int k=-3; k<=3; ++k)
                for (size_t z=0; z<sizeof zooms/sizeof *zooms; ++z) {
                    float home=homes[i], aspect=j*0.8f, pitch=k*0.5f, zoom=zooms[z];
                    float x=tanf(home*0.00872664626f), y=aspect ? x/aspect : 0;
                    float end=home;
                    if (aspect>0 && home>0 && home<180) {
                        float fit=reference_stock_fit(pitch,aspect,x,y,zoom);
                        if (fit != flex_stock_fit(pitch,aspect,x,y,zoom)) return 1;
                        end=fmaxf(fit,1.1f*home);
                    }
                    float positions[] = {0,home-1,home,home+1,nextafterf(end,0),end,nextafterf(end,360),360};
                    for (size_t s=0; s<sizeof positions/sizeof *positions; ++s) {
                        float a=0.25f, b=a, selected=positions[s];
                        float expected=reference_stock_transition(selected,home,pitch,aspect,x,y,zoom,&a);
                        float actual=flex_stock_transition(selected,home,pitch,aspect,x,y,zoom,&b);
                        if (expected!=actual || a!=b) {
                            fprintf(stderr,"stock mismatch selected=%g home=%g pitch=%g aspect=%g zoom=%g\n",
                                    selected,home,pitch,aspect,zoom);
                            return 1;
                        }
                        ++count;
                    }
                }
    printf("%d stock transitions identical\n",count);
    return 0;
}

static int face_masks(void) {
    const double fovs[] = {-1,0,1,60,90,125,179.99,180,200,270,359.99,360,361};
    const double zooms[] = {-2,-1,-0.5,0,0.5,1,2};
    int count = 0;
    for (size_t i=0; i<sizeof fovs/sizeof *fovs; ++i)
        for (size_t j=0; j<sizeof zooms/sizeof *zooms; ++j)
            for (int k=-4; k<=4; ++k)
                for (int a=0; a<=5; ++a) {
                    double f=fovs[i], z=zooms[j], p=k*0.39269908169872414, aspect=a*0.9;
                    int size = 64 << a;
                    if (flex_visible_faces(f,p,aspect,z,size,0) != reference_visible_faces(f,p,aspect,z,size,0))
                        return 1;
                    for (int net=0; net<=1; ++net)
                        if (flex_visible_faces_padded(f,p,aspect,z,size,net,0.005) !=
                            reference_visible_faces_padded(f,p,aspect,z,size,net,0.005)) return 1;
                    count += 3;
                }
    printf("%d face masks identical\n",count);
    return 0;
}

/* Exercise the generated particle function without requiring a Quake checkout.
   Capture the sprite while its stack frame is live. */
typedef struct { float org[3], color; } particle_t;
typedef struct { int width, height; float up, down, left, right; unsigned char pixels[4]; } mspriteframe_t;
static struct { int width; } vid;
static struct { mspriteframe_t *pspriteframe; float vright[3], vup[3], vpn[3]; } r_spritedesc;
static float r_origin[3] = {1,2,3}, flex_player_forward[3] = {1,0,0}, r_entorigin[3], modelorg[3];
static float flex_stock_scale = 256, flex_board_weight;
static int sprite_width, sprite_height, draws;
static mspriteframe_t drawn;
#define PARTICLE_Z_CLIP 8.0
#define VectorSubtract(a,b,c) do { for (int i=0;i<3;i++) c[i]=a[i]-b[i]; } while (0)
#define VectorCopy(a,b) memcpy(b,a,sizeof(float)*3)
#define DotProduct(a,b) (a[0]*b[0]+a[1]*b[1]+a[2]*b[2])
static float Length(float *v) { return sqrtf(DotProduct(v,v)); }
static float VectorNormalize(float *v) {
    float n = (float)sqrt(DotProduct(v,v));
    if (n) for (int i=0; i<3; ++i) v[i] *= 1/n;
    return n;
}
#define CrossProduct reference_board_cross
#include "quake_board.h"
#undef CrossProduct

static int quake_boards(void) {
    const float eye[] = {0,0,0}, forward[] = {1,0,0};
    const float poses[][6] = {{0,-1,0,0,0,1}, {0,0,1,0,1,0}, {-0.f,0,-1,0,-1,0}};
    const float offsets[] = {-1,-.0001f,-.00001f,0,.00001f,.0001f,1};
    int count = 0;
    for (int game=1; game<=2; ++game)
    for (int pose=0; pose<3; ++pose)
    for (int x=0; x<7; ++x)
    for (int z=-1; z<=1; ++z)
    for (int step=0; step<=8; ++step) {
        const float *right = poses[pose], *up = right+3;
        float origin[] = {offsets[x],0,(float)z}, weight = step/8.f;
        float got[3][3], ref[3][3];
        flex_quake_board(origin,eye,forward,right,up,weight,game==1 ? right[0] : 0,
                         got[0],got[1],got[2]);
        float *r=ref[0], *u=ref[1], *f=ref[2];
        VectorCopy(origin,f);
        if (!VectorNormalize(f)) VectorCopy(forward,f);
        r[0]=f[1]; r[1]=-f[0]; r[2]=0;
        if (VectorNormalize(r)<.0001f) {
            r[0]=right[0]; r[1]=right[1]; r[2]=0;
            if (!VectorNormalize(r)) {
                if (game==2) r[0]=0;
                r[1]=-1;
            }
        }
        reference_board_cross(r,f,u);
        VectorNormalize(u);
        reference_board_blend(right,up,r,u,weight);
        reference_board_cross(u,r,f);
        if (memcmp(got,ref,sizeof got)) return 1;
        ++count;
    }
    printf("%d Quake sprite frames identical\n",count);
    return 0;
}

static void FlexBoard(float *origin, float *right, float *up, float *forward) {
    if (right != r_spritedesc.vright || up != r_spritedesc.vup || forward != r_spritedesc.vpn ||
        memcmp(origin,r_entorigin,sizeof r_entorigin)) abort();
}
static void R_SetupAndDrawSprite(void) { drawn = *r_spritedesc.pspriteframe; draws++; }
#include "../../src/q1/WinQuake/flex/_cjc/particle.h"

static int particles(void) {
    for (int width=1; width<2720; ++width) {
        vid.width = width;
        /* A 3:4:5 triangle makes forward and radial depths exact. */
        int n = 1 + width%83;
        particle_t p = {{1.f+3*n, 2.f+4*n, 3.f}, (width%256)+.25f};
        for (int k=0; k<=2; k++) {
            flex_board_weight = k*.5f;
            draws = sprite_width = sprite_height = 0;
            FlexParticle(&p);
            float depth = (3+k)*n;
            if (draws != (depth >= 8)) return 1;
            if (!draws) continue;
            int pixels = (int)(32768/depth) >> (8-(int)(width/320.f+.5f));
            pixels = fmaxf(fmaxf(1,width/320), fminf(pixels,(int)(width/80.f+.5f)));
            float side = pixels*depth/flex_stock_scale;
            if (drawn.right != side || drawn.down != -side || drawn.up || drawn.left ||
                drawn.width != 1 || drawn.height != 1 || sprite_width != 1 || sprite_height != 1 ||
                drawn.pixels[0] != width%256 || modelorg[0] != -3*n || modelorg[1] != -4*n || modelorg[2]) return 1;
        }
    }
    puts("8157 Quake particle cases passed");
    return 0;
}

#ifdef __clang__
typedef float V3 __attribute__((ext_vector_type(3)));
typedef struct { V3 forward, right, up; float sx, sy; } PortalProjection;
static float dot3(V3 a, V3 b) { return a.x*b.x + a.y*b.y + a.z*b.z; }
#include "../../src/portal/flex/_cjc/portal_matrix.h"

static int check_portal_matrix(void) {
    for (int i = 0; i < 32; ++i) {
        float a = i * 0.2f, c = cosf(a), s = sinf(a);
        PortalProjection source = {{1,0,0}, {0,c,s}, {0,-s,c}, 0.7f+a, 1.2f};
        for (int j = 0; j < 32; ++j) {
            float b = j * 0.2f, x = cosf(b), y = sinf(b);
            PortalProjection view = {{x,y,0}, {-y,x,0}, {0,0,1}, 1.4f, 0.5f+b};
            float matrix[9];
            portal_ray_matrix(matrix, view, source);
            V3 axes[] = {source.right/source.sx, -source.up/source.sy, source.forward};
            for (int k = 0; k < 3; ++k) {
                if (matrix[k] != view.sx * dot3(view.right, axes[k]) ||
                    matrix[3+k] != -view.sy * dot3(view.up, axes[k]) ||
                    matrix[6+k] != dot3(view.forward, axes[k])) return 1;
            }
        }
    }
    puts("1024 Portal ray matrices identical");
    return 0;
}
#endif

static int coverage(void) {
    if (static_test() != -998.5 || static_test() != -997.0) return 1;
    if (spring_steps() || check_mario_fog()) return 1;
#ifdef __clang__
    if (check_portal_matrix()) return 1;
#endif
    if (check_doom_spans() || check_doom_angles() || check_quake_views() || quake_boards() || check_palette()) return 1;
    if (table_test(0) != 3 || table_test(1) != 18) return 1;
    if (particles() || remainder_test(-5) != -2 || toggle(~0u,31) != (~0u ^ (1u<<31))) return 1;
    for (int mask=0; mask<64; ++mask) {
        if (detail_mask(mask,0) != mask || detail_mask(mask,1) != (mask|64)) return 1;
        for (int j=0; j<=16; ++j) {
            double x = 3.141592653589793*j/16, y = x*0.75, k = (mask%5)/4.;
            double m = 0.5 + (mask%7)*0.25;
            int depth = j==16 ? 14 : j%9;
            unsigned known = mask | (j%2 ? 0x80000000u : 0);
            unsigned expected = reference_visibility_box(0,x,0,y,m,k,j==16,0.01,depth,known);
            if (flex_visibility_box(0,x,0,y,m,k,j==16,0.01,depth,known) != expected) return 1;
            for (int axis=0; axis<2; ++axis)
                if (reference_edge_covers(axis,x,0,y,0.8,m,k,8) != flex_edge_covers(axis,x,0,y,0.8,m,k,8))
                    return 1;
        }
    }
    puts("Masks, 1088 visibility boxes and 2176 edge tests identical");
    return 0;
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
    return worst > 1e-15 || guides() || boards() || coverage() || face_masks() || stock_fits() || panini() || inverse() || rays() || transitions() || zoom_trials() || aim_trials() || tiers() || face_sizes();
}
