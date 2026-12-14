static void flex_projection_ray(double x, double y, const struct flex_hud_projection *p, double *r)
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
    if (warp) ray = flex_normalize(ray);
    r[0] = ray.x; r[1] = ray.y; r[2] = ray.z;
}
