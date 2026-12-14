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

(def projection-options projection.generate/options)
(def endpoint
  {:externs '{abs [float float] copysign [float float float]}
   :fields '{flex-endpoint* {.last-ms double .progress float .initialized int .target int}}})

(defn compile-file [target name options]
  (let [source (slurp (if (= name "projection.clj") projection.generate/source (file name)))
        output (compiler/generate target source options)]
    (assert (= output (compiler/generate target source options)))
    output))

(defn generate [target] (compile-file target "projection.clj" projection-options))

(defn c-header []
  (str "#include <math.h>\n" (slurp (file "vectors.h")) "\n" (generate :c)))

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
        header (c-header)
        original (common "projection.h")
        ray (re-find #"(?s)static void flex_projection_ray.*?\n\}" original)
        modified (replace! original ray (str "#include \"generated.h\"\n" (slurp (file "ray.h"))))]
    (spit (out "transition.h") (compile-file :c "endpoint.clj" endpoint))
    (spit (out "original.h") original)
    (spit (out "generated.h") header)
    (spit (out "projection.h") modified)
    (spit (out "bake.c") (common "bake_resolution.c"))
    (let [flags ["-O2" "-I" dir "-I" (path "src/_common") (str (file "compare.c")) "-o"]]
      (apply run {} "cc" "-std=c99" (concat flags [(out "compare")]))
      (println "C" (run {} (out "compare")))
      (apply run {} "c++" "-x" "c++" "-std=c++17" (concat flags [(out "cpp")]))
      (println "C++" (run {} (out "cpp")))
      (apply run {} "emcc" "-sSINGLE_FILE" "-sENVIRONMENT=node" (concat flags [(out "wasm.js")]))
      (println "Wasm" (run {} "node" (out "wasm.js"))))
    (run {} "cc" "-O2" (out "bake.c") "-o" (out "bake"))
    (p/shell {:out (fs/file dir "table.h") :shutdown p/destroy} (out "bake"))
    (run {} "cmp" (path "src/_common/resolution_table.h") (out "table.h"))
    (println "Resolution table identical")))

(load-file (str (file "shader.clj")))
(case (first *command-line-args*)
  "c" (print (c-header))
  "glsl" (print (projection))
  "native" (print (compile-file :c "endpoint.clj" endpoint))
  nil (fs/with-temp-dir [dir {}]
        (negative-tests)
        (native (str dir))
        (webgl (str dir)))
  (throw (ex-info "Usage: bb tools/projection/check.clj [c|glsl|native]" {})))
