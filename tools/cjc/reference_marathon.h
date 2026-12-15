#pragma once
#include <cmath>
#include <initializer_list>
#include "_cjc/visibility.h"
#include "../../src/marathon/flex/_cjc/mercator.h"

// Pitch moves the window over a level panorama. All coordinates below are
// in the Mercator plane, before division by the viewport half-width.
namespace reference_marathon {
constexpr double pi = 3.14159265358979323846;
struct Lens {
    double m, width, shift;

    Lens(double degrees, double aim, double zoom = -2) {
        if (zoom < -1) zoom = -fmin(1, (360 - degrees) / 180);
        m = zoom < 0 ? 1 - zoom : 1 - zoom / 2;
        width = degrees >= 360 ? pi : 2 * atan(tan(degrees * pi / 720) / m);
        shift = asinh(aim / m);
    }

    // The longitude depends only on x. A vertical sprite column therefore
    // has one azimuth even when its head and feet straddle the horizon.
    double x(double longitude) const {
        return marathon_x(longitude, m);
    }

    double y(double longitude, double riseOverRadius) const {
        return marathon_y(longitude, riseOverRadius, m, shift);
    }

    bool fits(double sx, double sy, double aim, double aspect) const {
        double edge = atan(sx);
        if (x(edge) > width) return false;
        // Along a horizontal stock edge the argument of asinh is
        // (aim +/- sy) * (1-t²)/(m+t²/m), t=tan(longitude/2).
        // It is monotonic between center and corner, even with manual zoom.
        for (double h : {aim - sy, aim + sy}) {
            if (fabs(y(0, h)) > width/aspect ||
                fabs(y(edge, h*cos(edge))) > width/aspect) return false;
        }
        return true;
    }

    unsigned faces(double aspect, int size) const {
        double margin = 2.0 / size + 0.0001;
        auto hemisphere = [&](double height, unsigned pole) {
            if (height < 0) return 0u;
            return flex_visibility_box(0, width, 0, height, m, 0, 0, margin, 14, 0)
                   & (15u | pole);
        };
        return hemisphere(width/aspect + shift, 16) |
               hemisphere(width/aspect - shift, 32);
    }
};

inline double fit(double sx, double sy, double aim, double aspect, double zoom) {
    double lo = 1.1 * 360 * atan(sx) / pi, hi = 360;
    if (Lens(lo, aim, zoom).fits(sx, sy, aim, aspect)) return lo;
    for (int i = 0; i < 18; ++i) {
        double mid = (lo + hi) / 2;
        if (Lens(mid, aim, zoom).fits(sx, sy, aim, aspect)) hi = mid;
        else lo = mid;
    }
    return hi;
}
}
