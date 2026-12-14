typedef struct { double x, y; } flex_vec2;
typedef struct { double x, y, z; } flex_vec3;

static flex_vec2 flex_make2(double x, double y) {
    flex_vec2 v = {x, y};
    return v;
}

static flex_vec3 flex_make3(double x, double y, double z) {
    flex_vec3 v = {x, y, z};
    return v;
}

static flex_vec2 flex_scale2(flex_vec2 v, double s) {
    return flex_make2(v.x*s, v.y*s);
}

static flex_vec2 flex_mix2(flex_vec2 a, flex_vec2 b, double t) {
    return flex_make2((1-t)*a.x+t*b.x, (1-t)*a.y+t*b.y);
}

static flex_vec3 flex_mix3(flex_vec3 a, flex_vec3 b, double t) {
    return flex_make3((1-t)*a.x+t*b.x, (1-t)*a.y+t*b.y, (1-t)*a.z+t*b.z);
}

static flex_vec3 flex_normalize(flex_vec3 v) {
    double length = sqrt(v.x*v.x + v.y*v.y + v.z*v.z);
    return flex_make3(v.x/length, v.y/length, v.z/length);
}

/* Match projection.h at the rear singularity. GLSL uses hemisphere-specific formulas. */
static flex_vec2 flex_stereo_forward(flex_vec3 ray) {
    double radius = sqrt(ray.x*ray.x+ray.y*ray.y);
    double s = radius > 1e-12 ? tan(acos(fmax(-1.0, fmin(1.0, ray.z)))*0.5)/radius : 0.0;
    return flex_make2(ray.x*s, ray.y*s);
}

static flex_vec3 flex_stereo_inverse(flex_vec2 p) {
    double radius = sqrt(p.x*p.x+p.y*p.y);
    double angle = 2.0*atan(radius);
    double s = radius > 1e-12 ? sin(angle)/radius : 0.0;
    return flex_make3(p.x*s, p.y*s, cos(angle));
}
