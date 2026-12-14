(ns projection.webgl)

(def gl (.getContext (.createElement js/document "canvas") "webgl2"))

(defn shader [kind source]
  (let [s (.createShader gl kind)]
    (.shaderSource gl s source)
    (.compileShader gl s)
    (when-not (.getShaderParameter gl s gl.COMPILE_STATUS)
      (throw (js/Error. (.getShaderInfoLog gl s))))
    s))

(defn link [vert frag]
  (let [p (.createProgram gl)]
    (.attachShader gl p (shader gl.VERTEX_SHADER vert))
    (.attachShader gl p (shader gl.FRAGMENT_SHADER frag))
    (.linkProgram gl p)
    (when-not (.getProgramParameter gl p gl.LINK_STATUS)
      (throw (js/Error. (.getProgramInfoLog gl p))))
    p))

(def width 257)
(def height 65)
(def vertex "#version 300 es
void main() {
    gl_Position = vec4(gl_VertexID == 1 ? 3. : -1., gl_VertexID == 2 ? 3. : -1., 0., 1.);
}")

(defn setup []
  (when-not (.getExtension gl "EXT_color_buffer_float")
    (throw (js/Error. "Need floating-point color buffers")))
  (.bindFramebuffer gl gl.FRAMEBUFFER (.createFramebuffer gl))
  (.bindTexture gl gl.TEXTURE_2D (.createTexture gl))
  (.texStorage2D gl gl.TEXTURE_2D 1 gl.RGBA32F width height)
  (.framebufferTexture2D gl gl.FRAMEBUFFER gl.COLOR_ATTACHMENT0 gl.TEXTURE_2D
                         (.getParameter gl gl.TEXTURE_BINDING_2D) 0)
  (when-not (= gl.FRAMEBUFFER_COMPLETE (.checkFramebufferStatus gl gl.FRAMEBUFFER))
    (throw (js/Error. "Incomplete framebuffer")))
  (.viewport gl 0 0 width height))

(defn draw [program params pixels]
  (.useProgram gl program)
  (.uniform4fv gl (.getUniformLocation gl program "settings") params)
  (.drawArrays gl gl.TRIANGLES 0 3)
  (.readPixels gl 0 0 width height gl.RGBA gl.FLOAT pixels)
  (when-not (= gl.NO_ERROR (.getError gl))
    (throw (js/Error. "WebGL readback failed"))))

(defn compare-grid [test]
  (let [reference (link vertex test.reference)
        candidate (link vertex test.candidate)
        a (js/Float32Array. (* 4 width height))
        b (js/Float32Array. (.-length a))
        result #js {:name test.name :max -1 :signal 0}]
    (doseq [params test.cases]
      (draw reference params a)
      (draw candidate params b)
      (dotimes [i (.-length a)]
        (let [delta (js/Math.abs (- (aget a i) (aget b i)))]
          (when-not (js/Number.isFinite delta) (throw (js/Error. "Nonfinite pixel")))
          (when (> delta result.max)
            (set! result.max delta)
            (set! result.params params)
            (set! result.x (mod (js/Math.floor (/ i 4)) width))
            (set! result.y (js/Math.floor (/ i 4 width)))
            (set! result.channel (mod i 4)))))
      (when (not= (aget a 0) (aget a (* 4 (+ 64 (* width 16)))))
        (set! result.signal 1)))
    (when (or (zero? result.signal) (> result.max test.limit))
      (throw (js/Error. (js/JSON.stringify result))))
    result))

(defn report [text] (js/fetch "/result" #js {:method "POST" :body text}))
(try
  (setup)
  (doseq [pair js/window.programs] (link (or pair.vert vertex) pair.frag))
  (report (str "PASS " (js/JSON.stringify (.map js/window.tests compare-grid))))
  (catch :default e (report (str "FAIL " e))))
