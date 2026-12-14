(require '[cheshire.core :as json] '[clojure.edn :as edn])
(load-file (path "tools/runtime/squint.clj"))

(defn grid [name original generated cases]
  (let [wrap #(str "#version 300 es\nprecision highp float;\nuniform vec4 settings;\nout vec4 result;\n"
                   % "\nvoid main() {\n"
                   "    vec2 uv = (gl_FragCoord.xy - 0.5) / vec2(128., 32.) - 1.;\n"
                   "    vec2 plane = uv * radians(180.);\n"
                   "    float endpoint = settings.x;\n"
                   "    result = evaluate(plane, endpoint);\n}\n")]
    {:name name :reference (wrap original) :candidate (wrap generated) :cases cases :limit 0.0}))

(defn projection []
  (let [original (common "projection.glsl")
        stereo (re-find #"(?s)// Stereographic projection.*?(?=// Panini)" original)
        body (re-find #"(?s)    vec3 ray = flex_sphere.*?return ray;" original)]
    (assert stereo)
    (-> original
        (replace! (re-find #"(?s)vec3 flex_sphere.*?(?=// inverse projections)" original)
                  (str stereo (generate :glsl) "\n"))
        (replace! (re-find #"float lat = mix\(atan.*;" original) "float lat = flex_latitude(plane.y, endpoint);")
        (replace! body "    bool warp = mobiusScale != 1.0 || (fovDegrees == 360.0 && endpoint < 1.0);
    float tilt = clamp(abs(pitch) / (angularLimit * 0.5), 0.0, 1.0);
    return flex_project(lon, lat, mobiusScale, tilt, endpoint, warp, stockSlope);"))))

(defn for-grid [label body]
  (let [evaluate (str "\nvec4 evaluate(vec2 plane, float endpoint) { " body " }")]
    (grid label (str (common "projection.glsl") evaluate)
          (str (projection) evaluate) [[0 0 0 0]])))

(defn ray-grid []
  (let [evaluate "
vec4 evaluate(vec2 plane, float endpoint) {
    vec2 uv = plane / radians(180.);
    return vec4(flex_screen_ray(uv, settings.y, settings.z, settings.w, endpoint, uv*vec2(1.2,0.7)),1.);
}"]
    (grid "ray" (str (common "projection.glsl") evaluate) (str (projection) evaluate)
          (for [[angle scale blends] [[110 2 [-1 -0.75 -0.5 -0.25 0]]
                                      [180 1 [0]] [180 0.5 [0]] [359.999 1.000006 [0]]
                                      [360 1 [0 0.001 0.25 0.5 0.75 0.999 1]]]
                pitch [-1.570796 -0.8 0 0.4 1.570796] blend blends]
            [blend angle pitch scale]))))

(defn sphere []
  (compile-file :glsl "projection.clj" (assoc projection-options :only '#{flex-sphere})))

(defn film-grid []
  (let [zoom (re-find #"(?s)vec3 sourceRay\(.*?\n\}" (slurp (path "film/web/vertex.glsl")))
        evaluate (fn [expr]
                   (str zoom "\nvec4 evaluate(vec2 plane, float endpoint) {
    float lon = plane.x;
    float lat = settings.y == 0. ? plane.y * 0.5 : asin(tanh(plane.y * 10.));
    return vec4(sourceRay(" expr ", settings.x), 1.);
}"))]
    (assert zoom)
    (grid "film sphere and zoom" (evaluate "vec3(sin(lon)*cos(lat),sin(lat),cos(lon)*cos(lat))")
          (str (sphere) (evaluate "flex_sphere(lon,lat)"))
          (for [scale [0.5 1 2] mode [0 1]] [scale mode 0 0]))))

(defn shader-tests []
  (let [original (common "projection.glsl")
        lat (second (re-find #"float lat = (mix\(atan.*);" original))
        evaluate #(str "vec4 evaluate(vec2 plane, float endpoint) { return vec4(" % "); }")]
    (assert lat)
    [(grid "latitude" (evaluate lat)
           (str (projection) (evaluate "flex_latitude(plane.y, endpoint)"))
           (for [i (range -8 9)] [(/ i 8.0) 0 0 0]))
     (for-grid "forward" "vec2 p = flex_panini_forward(plane.x, plane.y * 0.5); return vec4(p,p);")
     (for-grid "inverse" "return vec4(flex_panini_inverse(plane),1.);")
     (ray-grid) (film-grid)]))

(require '[org.httpkit.server :as http] '[babashka.process :as p])

(defn film []
  (let [sphere (sphere)
        original (slurp (path "film/web/vertex.glsl"))
        updated (-> original
                    (replace! "void main()" (str sphere "\nvoid main()"))
                    (replace! "vec3(sin(lon)*cos(lat),sin(lat),cos(lon)*cos(lat))" "flex_sphere(lon,lat)"))
        frag (replace! (slurp (path "film/web/fragment.glsl")) "__GUIDE_SHADER__" (common "guide.glsl"))]
    (assert (= 2 (count (re-seq #"flex_sphere\(lon,lat\)" updated))))
    [{:vert original :frag frag} {:vert updated :frag frag}]))

(defn programs []
  (into (film)
        (for [shader [(common "projection.glsl") (projection)]]
          {:frag (-> (common "webgl/world.frag")
                     (replace! "#include \"projection.glsl\"" shader)
                     (replace! "#include \"guide.glsl\"" (common "guide.glsl")))})))

(defn webgl [dir]
  (let [browser (:browser (edn/read-string (slurp (path "tools/config/defaults.edn"))))
        exe (str "/Applications/" browser ".app/Contents/MacOS/" browser)
        page (str "<!doctype html><body><script>window.tests=" (json/generate-string (shader-tests))
                  ";window.programs=" (json/generate-string (programs)) ";</script><script src='/test.js'></script></body>")
        js (squint/bundle [(file "webgl.cljs")] {})
        done (promise)
        serve (fn [{:keys [uri body]}]
                (case uri
                  "/" {:headers {"content-type" "text/html"} :body page}
                  "/test.js" {:headers {"content-type" "application/javascript"} :body js}
                  "/result" (do (deliver done (slurp body)) {:status 204})
                  {:status 404}))
        stop (http/run-server serve {:ip "127.0.0.1" :port 0})]
    (try
      (let [proc (p/process [exe "--headless" "--mute-audio" "--no-first-run" "--disable-background-networking"
                             (str "--user-data-dir=" (fs/path dir "profile"))
                             (str "http://127.0.0.1:" (:local-port (meta stop)) "/")]
                            {:shutdown p/destroy :err :string})]
        (try
          (let [result (deref done 30000 "Browser timeout")]
            (assert (str/starts-with? result "PASS ") result)
            (println browser result))
          (finally (p/destroy proc) (deref proc 5000 nil))))
      (finally (stop)))))
