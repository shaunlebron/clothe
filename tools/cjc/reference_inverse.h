/* CPU HUD mapping before CJC, from 0814d29af. Uses the same forward projection. */
static void reference_projection_ray(double x, double y, const struct flex_hud_projection *p, double *r)
{
    flex_vec2 stock = {0, 0};
    if (p->blend < 0) {
        const float *s = p->stock;
        stock.x = 0.5*(s[1]+s[0] + (s[1]-s[0])*x/p->scale);
        stock.y = 0.5*(s[3]+s[2] + (s[3]-s[2])*y*p->aspect/p->scale);
    }
    int warp = !(p->m == 1.0 && p->blend == 1.0);
    double lat = flex_latitude(y, p->blend);
    flex_vec3 ray = flex_project(x, lat, p->m, p->k, p->blend, warp, stock);
    /* The inverse search compares unit directions. The shader normalizes downstream. */
    if (warp) ray = flex_normalize(ray);
    r[0] = ray.x; r[1] = ray.y; r[2] = ray.z;
}

/* Project a camera-space direction (+X right, +Y up, +Z forward) using automatic
   Möbius zoom. Horizontal FOV is in degrees, pitch in radians and aspect is width/height.
   For a negative endpoint blend, stock holds left/right/bottom/top frustum slopes.
   extent is the search area in viewport half-widths and half-heights.
   Use an extent above one for effects that straddle a screen edge. */
static int reference_projection_screen_extent(double vx, double vy, double vz,
    double degrees, double pitch, double aspect, double blend, const float *stock, double extent, double *u, double *v)
{
    const double pi = 3.14159265358979323846;
    double length = sqrt(vx*vx+vy*vy+vz*vz), target[3], r[3];
    double m, k, scale, limit_x, limit_y, x = 0, y = 0, best = 4;
    int i, j, axis, iteration;
    if (length < 1e-12) return 0;
    target[0] = vx/length; target[1] = vy/length; target[2] = vz/length;
    if (degrees >= 360.0 && blend == 1) {
        *u = 0.5+atan2(target[0], target[2])/(2.0*pi);
        *v = 0.5-asin(fmax(-1.0, fmin(1.0, target[1])))*aspect/(2.0*pi);
        return fabs(2.0 * *v - 1.0) <= extent;
    }
    m = degrees > 180.0 ? 1.0+(360.0-degrees)/180.0 : 2.0;
    k = fmin(1.0, fabs(pitch)/(pi*0.5));
    scale = 2.0*atan(tan(degrees*pi/720.0)/m);
    struct flex_hud_projection projection = {m, k, scale, aspect, blend, stock};
    limit_x = fmin(scale*extent, pi-1e-7);
    limit_y = scale*extent/aspect;
    if (blend > 0 && flex_latitude(limit_y, blend) > pi*0.5) {
        double low = 0, high = limit_y;
        for (i = 0; i < 30; ++i) {
            double mid = (low+high)*0.5;
            if (flex_latitude(mid, blend) < pi*0.5) low = mid;
            else high = mid;
        }
        limit_y = low;
    }
    /* a bounded seed search also covers rays behind the player at wide FOV */
    for (i = 0; i <= 8; ++i) for (j = 0; j <= 4; ++j) {
        double cx = limit_x*(i/4.0-1.0), cy = limit_y*(j/2.0-1.0), error = 0;
        reference_projection_ray(cx, cy, &projection, r);
        for (axis = 0; axis < 3; ++axis) error += (r[axis]-target[axis])*(r[axis]-target[axis]);
        if (error < best) { best = error; x = cx; y = cy; }
    }
    for (iteration = 0; iteration < 24 && best > 1e-14; ++iteration) {
        double rx[3], ry[3], aa = 0, ab = 0, bb = 0, ax = 0, by = 0;
        double determinant, dx, dy, step;
        reference_projection_ray(x, y, &projection, r);
        reference_projection_ray(x+1e-5, y, &projection, rx);
        reference_projection_ray(x, y+1e-5, &projection, ry);
        for (axis = 0; axis < 3; ++axis) {
            double a = (rx[axis]-r[axis])/1e-5, b = (ry[axis]-r[axis])/1e-5;
            aa += a*a; ab += a*b; bb += b*b;
            ax += a*(r[axis]-target[axis]); by += b*(r[axis]-target[axis]);
        }
        determinant = aa*bb-ab*ab;
        if (determinant < 1e-18) break;
        dx = (bb*ax-ab*by)/determinant; dy = (aa*by-ab*ax)/determinant;
        for (step = 1.0; step >= 1.0/128.0; step *= 0.5) {
            double cx = fmax(-limit_x, fmin(limit_x, x-step*dx));
            double cy = fmax(-limit_y, fmin(limit_y, y-step*dy)), error = 0;
            reference_projection_ray(cx, cy, &projection, r);
            for (axis = 0; axis < 3; ++axis) error += (r[axis]-target[axis])*(r[axis]-target[axis]);
            if (error < best) { best = error; x = cx; y = cy; break; }
        }
        if (step < 1.0/128.0) break;
    }
    if (best > 1e-10) return 0;
    *u = 0.5+x/(2.0*scale);
    *v = 0.5-y*aspect/(2.0*scale);
    return 1;
}
static inline int reference_projection_screen(double vx, double vy, double vz,
    double degrees, double pitch, double aspect, double blend, const float *stock, double *u, double *v)
{
    return reference_projection_screen_extent(vx, vy, vz, degrees, pitch, aspect, blend, stock, 1.0, u, v);
}
