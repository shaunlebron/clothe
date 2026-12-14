/* Independent pre-generator reference from da4042d69. */
static void reference_ray(double x, double y, const struct flex_hud_projection *p, double *r)
{
    double m = p->m, k = p->k;
    double lat = atan(sinh(y));
    if (p->blend > 0) lat += p->blend * (y - lat);
    double sx = sin(x)*cos(lat), sy = sin(lat), sz = cos(x)*cos(lat);
    if (m == 1.0 && p->blend == 1.0) {
        r[0] = sx; r[1] = sy; r[2] = sz;
    } else {
        double radius = sqrt(sx*sx+sy*sy);
        double stereo = radius > 1e-12 ? tan(acos(fmax(-1.0, fmin(1.0, sz)))*0.5)/radius : 0.0;
        double px = 2.0*tan(x*0.5);
        double py = (1.0+px*px*0.25)*tan(lat);
        double a, b, length;
        px = ((1.0-k)*px+k*sx*stereo)*m;
        py = ((1.0-k)*py+k*sy*stereo)*m;
        a = 2.0*atan(px*0.5);
        b = atan2(py, 1.0+px*px*0.25);
        radius = sqrt(px*px+py*py);
        stereo = radius > 1e-12 ? sin(2.0*atan(radius))/radius : 0.0;
        r[0] = (1.0-k)*sin(a)*cos(b)+k*px*stereo;
        r[1] = (1.0-k)*sin(b)+k*py*stereo;
        r[2] = (1.0-k)*cos(a)*cos(b)+k*cos(2.0*atan(radius));
        length = sqrt(r[0]*r[0]+r[1]*r[1]+r[2]*r[2]);
        r[0] /= length; r[1] /= length; r[2] /= length;
        if (p->blend > 0) {
            r[0] += p->blend*(sx-r[0]); r[1] += p->blend*(sy-r[1]); r[2] += p->blend*(sz-r[2]);
            length = sqrt(r[0]*r[0]+r[1]*r[1]+r[2]*r[2]);
            r[0] /= length; r[1] /= length; r[2] /= length;
        }
    }
    if (p->blend < 0) {
        const float *s = p->stock;
        double rx = 0.5*(s[1]+s[0] + (s[1]-s[0])*x/p->scale);
        double ry = 0.5*(s[3]+s[2] + (s[3]-s[2])*y*p->aspect/p->scale);
        double norm = sqrt(rx*rx+ry*ry+1), t = -p->blend;
        r[0] += t*(rx/norm-r[0]); r[1] += t*(ry/norm-r[1]); r[2] += t*(1/norm-r[2]);
        norm = sqrt(r[0]*r[0]+r[1]*r[1]+r[2]*r[2]);
        r[0] /= norm; r[1] /= norm; r[2] /= norm;
    }
}
