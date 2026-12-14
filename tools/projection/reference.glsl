// Independent pre-generator reference from da4042d69.
// FlexFOV projection primitives, adapted from shaunlebron/flexfov-sm64.
// Rays are unit length with +Z forward. Angles are in radians.
vec3 flex_sphere(float lon, float lat) {
    return vec3(sin(lon) * cos(lat), sin(lat), cos(lon) * cos(lat));
}

// Stereographic projection
vec2 flex_stereo_forward(vec3 ray) {
    if (ray.z >= 0.0) return ray.xy / (1.0 + ray.z);
    // Opposite hemisphere: avoid cancellation in 1 + z near the rear pole.
    float radius = length(ray.xy);
    if (radius == 0.0) return vec2(0.0);
    return (ray.xy / radius) * ((1.0 - ray.z) / radius);
}

vec3 flex_stereo_inverse(vec2 plane) {
    float radius = length(plane);
    if (radius == 0.0) return vec3(0.0, 0.0, 1.0);
    float angle = 2.0 * atan(radius);
    return vec3((plane / radius) * sin(angle), cos(angle));
}

// Panini projection
vec2 flex_panini_forward(float lon, float lat) {
    float x = 2.0 * tan(lon * 0.5);
    return vec2(x, (1.0 + x * x * 0.25) * tan(lat));
}

vec3 flex_panini_inverse(vec2 plane) {
    // Closed form for d = 1 avoids a quadratic with cancellation near +/-pi.
    float lon = 2.0 * atan(plane.x * 0.5);
    float lat = atan(plane.y, 1.0 + plane.x * plane.x * 0.25);
    return flex_sphere(lon, lat);
}

// inverse projections return this when uv is out of bounds
const vec3 flex_outside_ray = vec3(-1.0);

// Mobius scale (used for zooming Mercator and Equirect)
float flex_mobius_scale(float zoom) {
    return zoom >= 0.0 ? mix(1.0, 0.5, zoom) : mix(1.0, 2.0, -zoom);
}

// Original flexfov-sm64 fullscreen quad, with its FOV anchored to the inner 4:3 window:
//
// u<-1     u=-1          u=0           u=1      u>1
//  *--------|-------------|-------------|--------*  v=3/4
//  |        :                           :        |
//  |        :         inner 4:3         :        |
//  |        :                           :        |
//  |        :                           :        |
//  |        :             o             :        -  v=0
//  |        :          (origin)         :        |
//  |        :                           :        |
//  |        :                           :        |
//  |        :                           :        |
//  *--------|---------------------------|--------*  v=-3/4
//            <------- desired fov ----->
//
// In the browser ports the desired horizontal FOV spans the whole window.
// u=-1 and u=1 are the left and right screen edges. The origin stays centered,
// and the top and bottom are at v=+/-height/width (+/-3/4 for a 4:3 window).
// Use Mercator below 360 degrees and equirectangular at the full panorama.
vec3 flex_screen_ray(vec2 uv, float fovDegrees, float pitch, float mobiusScale,
                     float endpoint, vec2 stockSlope) {
    const float angularLimit = radians(180.0);
    // Set the horizontal scale by aligning u=1,v=0 with lat=0,lon=fov/2.
    float quarterAngle = radians(fovDegrees) * 0.25;
    float halfWidth = fovDegrees >= 360.0 ? radians(180.0)
        : 2.0 * atan(sin(quarterAngle), mobiusScale * cos(quarterAngle));
    vec2 plane = uv * halfWidth;
    float lon = plane.x;
    if (abs(lon) > angularLimit) return flex_outside_ray;
    float lat = mix(atan((exp(plane.y) - exp(-plane.y)) * 0.5), plane.y, max(endpoint, 0.0));
    if (abs(lat) > angularLimit * 0.5) {
        return flex_outside_ray;
    }

    vec3 ray = flex_sphere(lon, lat);
    // At intermediate pitch the blended forward and inverse maps do not cancel
    // exactly at unit scale. Carry their limiting ray through the top handoff.
    if (mobiusScale != 1.0 || (fovDegrees == 360.0 && endpoint < 1.0)) {
        // “Flex” projection between Panini and Stereographic (using camPitch):
        // a level camera uses Panini; looking straight up or down uses stereographic.
        float tilt = clamp(abs(pitch) / (angularLimit * 0.5), 0.0, 1.0);
        vec2 projected = mix(flex_panini_forward(lon, lat), flex_stereo_forward(ray), tilt);
        vec2 scaled = projected * mobiusScale;
        vec3 warped = mix(flex_panini_inverse(scaled), flex_stereo_inverse(scaled), tilt);
        ray = endpoint > 0.0 ? mix(normalize(warped), ray, endpoint) : warped;
    }
    if (endpoint < 0.0)
        ray = mix(normalize(ray), normalize(vec3(stockSlope, 1.0)), -endpoint);
    return ray;
}
