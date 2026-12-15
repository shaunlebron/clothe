#ifndef REFERENCE_BILLBOARD_H
#define REFERENCE_BILLBOARD_H
#include <math.h>

static inline float reference_board_dot(const float a[3], const float b[3])
{
    return a[0]*b[0] + a[1]*b[1] + a[2]*b[2];
}

static inline void reference_board_cross(const float a[3], const float b[3], float c[3])
{
    c[0] = a[1]*b[2] - a[2]*b[1];
    c[1] = a[2]*b[0] - a[0]*b[2];
    c[2] = a[0]*b[1] - a[1]*b[0];
}

/* Rotate an orthonormal sprite frame from the player's screen plane to its
   target. Resolve yaw, pitch and roll in the shared player frame so even
   opposite orientations retain the quad's size and handedness. */
static inline void reference_board_blend(const float stock_x[3], const float stock_y[3],
                                    float x[3], float y[3], float weight)
{
    if (weight >= 1) return;
    float stock_z[3], normal[3];
    reference_board_cross(stock_x, stock_y, stock_z);
    reference_board_cross(x, y, normal);
    float nx = reference_board_dot(normal, stock_x);
    float ny = reference_board_dot(normal, stock_y);
    float nz = reference_board_dot(normal, stock_z);
    float horizontal = hypotf(nx, nz);
    /* SM64 overrides atan2f with its engine angle convention. */
    float yaw = horizontal > 1e-6f ? atan2(nx, nz) : 0;
    float pitch = atan2(ny, horizontal);
    float xx = reference_board_dot(x, stock_x), xy = reference_board_dot(x, stock_y);
    float xz = reference_board_dot(x, stock_z);
    float sy = sinf(yaw), cy = cosf(yaw);
    float roll = atan2(xy*cosf(pitch) - (xx*sy + xz*cy)*sinf(pitch), xx*cy - xz*sy);

    sy = sinf(weight*yaw);
    cy = cosf(weight*yaw);
    float sp = sinf(weight*pitch), cp = cosf(weight*pitch);
    float sr = sinf(weight*roll), cr = cosf(weight*roll);
    for (int i = 0; i < 3; ++i) {
        float right = cy*stock_x[i] - sy*stock_z[i];
        float up = cp*stock_y[i] - sp*(sy*stock_x[i] + cy*stock_z[i]);
        x[i] = cr*right + sr*up;
        y[i] = cr*up - sr*right;
    }
}
#endif
