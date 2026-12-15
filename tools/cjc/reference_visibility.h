#ifndef REFERENCE_VISIBILITY_H
#define REFERENCE_VISIBILITY_H
#include <math.h>

/* Bounds over screen rectangles, rather than point samples, keep even thin
   visible slivers. Bits follow front, right, back, left, up, down. The shader
   mappings are in flexfov_shader.h and flexfov_fp.glsl; keep these in step. */
struct reference_range { double lo, hi; };
static struct reference_range reference_range_make(double lo, double hi)
{
    struct reference_range r; r.lo = lo; r.hi = hi; return r;
}
static struct reference_range reference_range_add(struct reference_range a, struct reference_range b)
{
    return reference_range_make(a.lo+b.lo, a.hi+b.hi);
}
static struct reference_range reference_range_scale(struct reference_range a, double b)
{
    return reference_range_make(a.lo*b, a.hi*b);
}
static struct reference_range reference_range_mul(struct reference_range a, struct reference_range b)
{
    double aa = a.lo*b.lo, ab = a.lo*b.hi, ba = a.hi*b.lo, bb = a.hi*b.hi;
    return reference_range_make(fmin(fmin(aa,ab),fmin(ba,bb)), fmax(fmax(aa,ab),fmax(ba,bb)));
}
static struct reference_range reference_range_div(struct reference_range a, struct reference_range b)
{
    return reference_range_mul(a, reference_range_make(1.0/b.hi, 1.0/b.lo));
}
static struct reference_range reference_range_square(struct reference_range a)
{
    return reference_range_make(a.lo*a.lo, a.hi*a.hi);
}
static struct reference_range reference_range_sqrt(struct reference_range a)
{
    return reference_range_make(sqrt(a.lo), sqrt(a.hi));
}
static struct reference_range reference_range_mix(struct reference_range a, struct reference_range b, double k)
{
    return reference_range_add(reference_range_scale(a,1-k), reference_range_scale(b,k));
}

/* Component bounds for every projected ray in a positive screen quadrant box. */
static int reference_ray_bounds(double x0, double x1, double y0, double y1,
    double m, double k, int equirect, struct reference_range bounds[3])
{
    const double pi = 3.14159265358979323846;
    struct reference_range one = {1,1}, x, y, z, cx, sx, cy, sy, px, py, xx, yy, den, norm;
    double lat0 = equirect ? y0 : atan(sinh(y0));
    double lat1 = equirect ? y1 : atan(sinh(y1));
    cx = reference_range_make(cos(x1), cos(x0));
    sx = reference_range_make(fmin(sin(x0),sin(x1)), x0 <= pi/2 && x1 >= pi/2 ? 1 : fmax(sin(x0),sin(x1)));
    cy = reference_range_make(cos(lat1), cos(lat0));
    sy = reference_range_make(sin(lat0), sin(lat1));
    x = reference_range_mul(sx,cy); y = sy; z = reference_range_mul(cx,cy);
    if (m != 1) {
        den = reference_range_add(one,z);
        /* The rear pole is singular in the forward plane mapping. */
        if (den.lo < 1e-12) return 0;
        px = reference_range_make(2*tan(x0/2),2*tan(x1/2));
        py = reference_range_mul(reference_range_add(one,reference_range_scale(reference_range_square(px),0.25)),
            reference_range_make(tan(lat0),tan(lat1)));
        px = reference_range_scale(reference_range_mix(px,reference_range_div(x,den),k),m);
        py = reference_range_scale(reference_range_mix(py,reference_range_div(y,den),k),m);
        xx = reference_range_square(px); yy = reference_range_square(py);
        den = reference_range_add(one,reference_range_scale(xx,0.25));
        norm = reference_range_sqrt(reference_range_add(reference_range_square(den),yy));
        den = reference_range_add(one,reference_range_add(xx,yy));
        x = reference_range_mix(reference_range_div(px,norm),reference_range_div(reference_range_scale(px,2),den),k);
        y = reference_range_mix(reference_range_div(py,norm),reference_range_div(reference_range_scale(py,2),den),k);
        z = reference_range_mix(reference_range_div(reference_range_make(1-xx.hi/4,1-xx.lo/4),norm),
            reference_range_div(reference_range_make(1-xx.hi-yy.hi,1-xx.lo-yy.lo),den),k);
    }
    bounds[0] = x; bounds[1] = y; bounds[2] = z;
    return 1;
}

static unsigned reference_visibility_box(double x0, double x1, double y0, double y1,
    double m, double k, int equirect, double margin, int depth, unsigned known)
{
    struct reference_range bounds[3];
    unsigned mask = 0;
    if (reference_ray_bounds(x0,x1,y0,y1,m,k,equirect,bounds)) {
        struct reference_range x = bounds[0], y = bounds[1], z = bounds[2];
        double zmin = fmax(0,fmax(z.lo,-z.hi));
        if (z.hi+margin >= fmax(x.lo,y.lo)) mask |= 1;
        if (-z.lo+margin >= fmax(x.lo,y.lo)) mask |= 4;
        if (x.hi+margin >= fmax(y.lo,zmin)) mask |= 2|8;
        if (y.hi+margin >= fmax(x.lo,zmin)) mask |= 16|32;
    } else mask = 63;
    if (!(mask & ~known)) return known;
    /* Subdivision uncertainty is deliberately retained at the boundary. */
    if (!depth || mask == 1 || mask == 4 || mask == (2|8) || mask == (16|32)) return known|mask;
    if (x1-x0 >= y1-y0) {
        double mid = (x0+x1)/2;
        known = reference_visibility_box(x0,mid,y0,y1,m,k,equirect,margin,depth-1,known);
        return reference_visibility_box(mid,x1,y0,y1,m,k,equirect,margin,depth-1,known);
    } else {
        double mid = (y0+y1)/2;
        known = reference_visibility_box(x0,x1,y0,mid,m,k,equirect,margin,depth-1,known);
        return reference_visibility_box(x0,x1,mid,y1,m,k,equirect,margin,depth-1,known);
    }
}

static unsigned reference_visible_faces_padded(double degrees, double pitch, double aspect,
    double zoom, int face_size, int cube_net, double extra_margin)
{
    const double pi = 3.14159265358979323846;
    double m, k, scale, height;
    if (!(aspect > 0) || !(degrees > 0 && degrees <= 360)) return 63;
    if (cube_net) return 4/aspect + 2.0/fmax(1,face_size) + 0.0001 >= 1 ? 63 : 15;
    if (zoom < -1) zoom = degrees > 180 ? -(360-degrees)/180 : -1;
    zoom = fmax(-1,fmin(1,zoom));
    m = zoom >= 0 ? 1-zoom/2 : 1-zoom;
    k = fmin(1,fabs(pitch)/(pi/2));
    scale = degrees >= 360 ? pi : 2*atan(tan(degrees*pi/720)/m);
    height = fmin(scale/aspect, degrees >= 360 ? pi/2 : 20);
    /* Include the cubemap's bilinear footprint and shader roundoff. A unit
       direction's components are at most one, so this absolute pad is safe. */
    return reference_visibility_box(0,scale,0,height,m,k,degrees >= 360,
        extra_margin+2.0/fmax(1,face_size)+0.0001,14,0);
}
static unsigned reference_visible_faces(double degrees, double pitch, double aspect,
    double zoom, int face_size, int cube_net)
{
    return reference_visible_faces_padded(degrees,pitch,aspect,zoom,face_size,cube_net,0);
}
#endif
