#ifndef REFERENCE_STOCK_FIT_H
#define REFERENCE_STOCK_FIT_H
#include "reference_visibility.h"

/* On each screen edge the rectilinear ray lies on its stock frustum plane.
   If the Flex ray lies outside that plane, every normalized mix does too.
   Bound complete edge intervals, including the gaps between sample points. */
static int reference_edge_covers(int axis, double fixed, double lo, double hi,
    double slope, double m, double tilt, int depth)
{
    struct reference_range r[3];
    int valid = axis == 0 ? reference_ray_bounds(fixed, fixed, lo, hi, m, tilt, 0, r)
                          : reference_ray_bounds(lo, hi, fixed, fixed, m, tilt, 0, r);
    if (valid && r[axis].lo >= slope*r[2].hi) return 1;
    if (!depth || (valid && r[axis].hi < slope*r[2].lo)) return 0;
    double mid = (lo+hi)*0.5;
    return reference_edge_covers(axis, fixed, lo, mid, slope, m, tilt, depth-1) &&
           reference_edge_covers(axis, fixed, mid, hi, slope, m, tilt, depth-1);
}

/* With ordinary Möbius magnification the extrema of the stock frame are on
   its center axes. Positive manual zoom can move an extremum toward a corner,
   so in that mode check the full edges. Ray-plane tests need no normalization. */
static int reference_extent_fits(int axis, double fixed, double across, double slope, double m, double tilt)
{
    if (m < 1) return reference_edge_covers(axis, fixed, 0, across, slope, m, tilt, 8);
    struct reference_range ray[3];
    double x = axis == 0 ? fixed : 0, y = axis == 1 ? fixed : 0;
    return reference_ray_bounds(x, x, y, y, m, tilt, 0, ray) && ray[axis].lo >= slope*ray[2].hi;
}

static float reference_stock_fit(float pitch, float aspect, float horizontal, float vertical, float zoom)
{
    const double pi = 3.14159265358979323846;
    double tilt = fmin(1, fabs(pitch)/(pi*0.5));
    double lo = 0, hi = 359.999;
    for (int i = 0; i < 15; ++i) {
        double degrees = (lo+hi)*0.5;
        double z = zoom < -1 ? -fmin(1, (360-degrees)/180) : fmin(1,zoom);
        double m = z >= 0 ? 1-z*0.5 : 1-z;
        double width = 2*atan(tan(degrees*pi/720)/m), height = width/aspect;
        if (reference_extent_fits(0, width, height, horizontal, m, tilt) &&
            reference_extent_fits(1, height, width, vertical, m, tilt))
            hi = degrees;
        else lo = degrees;
    }
    return (float)hi;
}

static inline float reference_stock_transition(float selected, float home, float pitch, float aspect,
    float horizontal, float vertical, float zoom, float *blend)
{
    static struct { float pitch, aspect, x, y, zoom, fit; } last;
    if (selected == 0) { *blend = -1; return 0; }
    if (selected < home || selected >= 360 || !(aspect > 0 && home > 0 && home < 180))
        return selected;
    pitch = fabsf(pitch);
    if (last.fit == 0 || pitch != last.pitch || aspect != last.aspect || horizontal != last.x ||
        vertical != last.y || zoom != last.zoom) {
        last.pitch = pitch; last.aspect = aspect; last.x = horizontal; last.y = vertical; last.zoom = zoom;
        last.fit = reference_stock_fit(pitch, aspect, horizontal, vertical, zoom);
    }
    /* Give billboards room to turn even when pitch brings the fit close to stock. */
    float end = fmaxf(last.fit, 1.1f * home);
    if (selected < end) {
        /* The shader encodes the stock-to-Flex blend as -1 to 0. */
        *blend = (selected-home)/(end-home)-1;
        return end;
    }
    return selected;
}
#endif
