(require '[babashka.process :as p] '[babashka.fs :as fs] '[clojure.string :as str])
(def here (fs/parent (fs/canonicalize *file*)))
(defn file [name] (fs/file here name))
(load-file (str (file "../launcher/common.clj")))
(load-file (str (file "generate.clj")))
(require '[launcher.common :refer [path run]] '[projection.compiler :as compiler])

(defn common [name] (slurp (path "src/_common" name)))
(defn replace! [source before after]
  (assert (str/includes? source before) (str "Missing reference: " before))
  (str/replace source before after))

(def endpoint
  {:externs '{abs [float float] copysign [float float float]}
   :fields '{flex-endpoint* {.last-ms double .progress float .initialized int .target int}}})

(defn transition []
  (compiler/generate :c (slurp (file "endpoint.clj")) endpoint))

(defn negative-tests []
  (doseq [[target input options] [[:glsl (slurp (file "endpoint.clj")) endpoint]
                                  [:glsl "(defn ^double f [^double x] (mix x (vec2 x x) x))" {}]
                                  [:c "(defn ^double f [^double x] y)" {}]
                                  [:c "(defn ^double f [^double x] (let [a-b x a_b x] x))" {}]
                                  [:c "(defn ^double f [^double x] (set! x 0.0) x)" {}]]]
    (assert (try (compiler/generate target input options) false
                 (catch clojure.lang.ExceptionInfo _ true))
            (str "Accepted invalid source " input))))

(defn native [dir]
  (let [out #(str (fs/path dir %))
        code (transition)]
    (assert (= code (transition)))
    (spit (out "transition.h") code)
    (let [flags ["-O2" "-I" dir "-I" (path "src/_common") (str (file "compare.c")) "-o"]]
      (apply run {} "cc" "-std=c99" (concat flags [(out "compare")]))
      (println "C" (run {} (out "compare")))
      (apply run {} "c++" "-x" "c++" "-std=c++17" (concat flags [(out "cpp")]))
      (println "C++" (run {} (out "cpp")))
      (apply run {} "emcc" "-sSINGLE_FILE" "-sENVIRONMENT=node" (concat flags [(out "wasm.js")]))
      (println "Wasm" (run {} "node" (out "wasm.js"))))
    (run {} "cc" "-O2" (path "src/_common/bake_resolution.c") "-o" (out "bake"))
    (p/shell {:out (fs/file dir "table.h") :shutdown p/destroy} (out "bake"))
    (run {} "cmp" (path "src/_common/resolution_table.h") (out "table.h"))
    (println "Resolution table identical")))

(load-file (str (file "shader.clj")))
(projection.generate/refresh true)
(case (first *command-line-args*)
  "c" (print (common "projection.h"))
  "glsl" (print (common "projection.glsl"))
  "native" (print (transition))
  nil (fs/with-temp-dir [dir {}]
        (assert (= (projection.generate/outputs) (projection.generate/outputs)))
        (negative-tests)
        (native (str dir))
        (webgl (str dir)))
  (throw (ex-info "Usage: bb tools/projection/check.clj [c|glsl|native]" {})))
