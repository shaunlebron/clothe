# Reading C and Clothe side by side

Try reading each pair with a question in mind. Can you find the loop
bounds, the operation that repeats, or the thing that changes? These are
excerpts from the handwritten C references and the Clothe we maintain.
The C excerpts retain their original formatting apart from outer indentation.

## How many directions do we try?

To place a point on screen, we first look for a promising direction on a
grid. Then we refine the best guess.

[Original C](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/reference_inverse.h)

```c
for (i = 0; i <= 8; ++i) for (j = 0; j <= 4; ++j) {
    double cx = limit_x*(i/4.0-1.0), cy = limit_y*(j/2.0-1.0), error = 0;
    reference_projection_ray(cx, cy, &projection, r);
    for (axis = 0; axis < 3; ++axis) error += (r[axis]-target[axis])*(r[axis]-target[axis]);
    if (error < best) { best = error; x = cx; y = cy; }
}
```

[Clothe](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/projection.h.clo)

```clojure
(dotimes [i 9 j 5]
  (var cx :- double (* limit-x (- (/ i 4.0) 1.0)))
  (var cy :- double (* limit-y (- (/ j 2.0) 1.0)))
  (flex-projection-ray cx cy &projection r)
  (var error :- double (flex-ray-error r target))
  (when (< error best)
    (set! best error)
    (set! x cx)
    (set! y cy)))
```

Nine columns, five rows. The binding vector puts each index beside its
count. The first index varies slowest. In C you also have to read the
starting values, inclusive bounds and increments to recover that shape.

The three `set!` forms make it easy to see what we keep when a better
candidate turns up. There’s a separate refactoring here too. Both the
grid search and the refinement step now call `flex-ray-error`.

## What changes from red to green to blue?

Manifold Garden builds a neutral color lookup table. Each channel picks a
level from 0 to 31 and rounds it to a byte.

[Original C](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/manifold/reference_camera.h)

```c
if(!rgb[3]) for(int i=0;i<32768;i++) {
    rgb[4*i]=((i%32)*255+15)/31;
    rgb[4*i+1]=((i/1024)*255+15)/31;
    rgb[4*i+2]=((i/32%32)*255+15)/31;
    rgb[4*i+3]=255;
}
```

[Clothe](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/manifold/Grade.h.clo), with the helper shown first

```clojure
(defn ramp :- int [level :- int]
  (quot (+ (* level 255) 15) 31))

(when (not (get rgb 3))
  (dotimes [i 32768]
    (set! rgb (* 4 i) (ramp (rem i 32)))
    (set! rgb (+ (* 4 i) 1) (ramp (quot i 1024)))
    (set! rgb (+ (* 4 i) 2) (ramp (rem (quot i 32) 32)))
    (set! rgb (+ (* 4 i) 3) 255)))
```

Read the last argument of each `set!`. The first three values start
with `ramp`, and the fourth is a constant for full opacity. Naming the rounding rule would help in C too. What the
s-expressions add is the same reading order for assignment, a function
call and integer arithmetic. The operation comes first, then its operands.

## Where is the dot product easiest to recognize?

[Original C](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/tools/checks/clothe/references/reference_billboard.h)

```c
static inline float reference_board_dot(const float a[3], const float b[3])
{
    return a[0]*b[0] + a[1]*b[1] + a[2]*b[2];
}
```

[Clothe](https://github.com/shaunlebron/flexfov/blob/73a764c9fb5d6a768090fac10586ca4aa6ac8f8f/src/_common/billboard.h.clo)

```clojure
(defn flex-board-dot :- float [a :- [(const float) 3], b :- [(const float) 3]]
  (+ (* (get a 0) (get b 0))
     (* (get a 1) (get b 1))
     (* (get a 2) (get b 2))))
```

Here I can read the entire formula at a glance in C. Clothe makes the three
pairs easy to check vertically, but six `get` forms compete with the
arithmetic. This is a useful test for future syntax changes. Can we make
the pairs as easy to recognize as the loop dimensions above?
