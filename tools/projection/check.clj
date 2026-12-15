(require '[babashka.process :as p]
         '[babashka.fs :as fs]
         '[clojure.string :as str])
(def here (fs/parent (fs/canonicalize *file*)))
(defn file [name] (fs/file here name))
(load-file (str (file "../launcher/common.clj")))
(load-file (str (file "generate.clj")))
(require '[launcher.common :refer [path run]]
         '[projection.compiler :as compiler])

(defn common [name] (slurp (path "src/_common" name)))
(defn replace! [source before after]
  (assert (str/includes? source before) (str "Missing reference: " before))
  (str/replace source before after))

(def endpoint
  {:externs '{abs [float float] copysign [float float float]}
   :fields '{flex-endpoint* {.last-ms double .progress float .initialized int .target int}}})

(defn transition []
  (let [input (file "endpoint.clj")
        module (compiler/read-module (slurp input))]
    (assert (= [:c-header] (:outputs module)))
    (:code (first (compiler/compile-module module input endpoint)))))

(defn module-tests [dir]
  (let [source (fs/file dir "camera.cjc")
        out (fs/path dir "generated")
        compile-file #(p/shell {:continue true :shutdown p/destroy :out :string :err :string}
                               "bb" (str (file "compile.clj")) (str %) (str out))
        invoke #(compile-file source)
        function "(defn ^double half-angle [^double x] (* x 0.5))"
        module (str "(ns flex.camera {:outputs [:c-header :c :cpp :objc :objcpp :glsl]})\n" function)]
    (doseq [bad [""
                 "(ns flex.camera {:outputs []})"
                 "(ns flex.camera {:outputs [:c :c]})"
                 "(ns flex.camera {:outputs [:unknown]})"
                 "(ns flex.camera {:outputs [:c :glsl]}) (defn ^int f [^int x] x)"
                 "(ns flex.camera {:outputs [:c]})"
                 "(ns flex.camera.c {:outputs [:c :glsl]})"]]
      (spit source (str bad "\n" function))
      (assert (not (zero? (:exit (invoke)))))
      (assert (not (fs/exists? out))))
    (let [single (fs/file dir "camera.c.cjc")]
      (doseq [bad ["(ns flex.camera {:outputs [:c]})"
                   "(ns flex.camera.cpp {:outputs [:c]})"
                   "(ns flex.camera.cpp {:outputs [:cpp]})"
                   "(ns flex.camera {:outputs [:c :glsl]})"
                   "(ns flex.camera.c {:outputs [:c]}) (defn ^vec2 f [^double x] (vec2 x x))"]]
        (spit single (str bad "\n" function))
        (assert (not (zero? (:exit (compile-file single)))))
        (assert (not (fs/exists? out)))))
    (spit source module)
    (fs/create-dirs out)
    (let [existing (fs/file out "camera.glsl")]
      (spit existing "// handwritten")
      (assert (str/includes? (:err (invoke)) "Refusing to replace"))
      (assert (= "// handwritten" (slurp existing)))
      (assert (not (fs/exists? (fs/path out "camera.h"))))
      (fs/delete existing))
    (let [result (invoke)] (assert (zero? (:exit result)) (:err result)))
    ;; Each single-output module must find the identical file already generated above.
    (doseq [[kind [_ suffix]] compiler/formats]
      (let [single (fs/file dir (str "camera" suffix ".cjc"))]
        (spit single (str "(ns flex.camera" suffix " {:outputs [" kind "]})\n" function))
        (let [result (compile-file single)]
          (assert (and (zero? (:exit result)) (empty? (:out result))) (str result)))))
    (doseq [ext ["c" "cpp" "m" "mm"]]
      (run {} "clang" "-Wall" "-Werror" "-c" (str (fs/path out (str "camera." ext)))
           "-o" (str (fs/path out (str ext ".o")))))
    (let [client (fs/file dir "client.c")]
      (spit client "#include \"generated/camera.h\"\nint main(void) {return half_angle(6.0) != 3.0;}\n")
      (run {} "cc" (str client) "-o" (str (fs/path dir "client")))
      (run {} (str (fs/path dir "client"))))
    (assert (str/includes? (slurp (fs/file out "camera.glsl")) "float half_angle(float x)"))
    (let [result (invoke)]
      (assert (and (zero? (:exit result)) (empty? (:out result)))))
    (println "Verified module output selection, native compilation and unchanged rebuilds")))

(defn negative-tests []
  (doseq [[target input options] [[:c "(defn ^int f [] (recur 1))" {}]
                                  [:c "(defn ^int f [] (loop [i 1] (recur 1.0)))" {}]
                                  [:c "(defn ^int f [] (loop [i 1] (+ (recur i) 1)))" {}]
                                  [:c "(defn ^int f [] (loop [i 1] (if (< i 2) (recur 2) 1.0)))" {}]
                                  [:c "(defn ^int f [^int x-y] (loop [x_y 1] x_y))" {}]
                                  [:glsl "(defn ^double f [] (loop [x 1.0] x))" {}]
                                  [:glsl "(defn ^float f [^flex-endpoint* state] (.progress state))" endpoint]
                                  [:glsl "(defn ^double f [^double x] (mix x (vec2 x x) x))" {}]
                                  [:c "(defn ^double f [^double x] y)" {}]
                                  [:c "(defn ^double f [^double x] (let [a-b x a_b x] x))" {}]
                                  [:c "(defn ^double f [^double x] (set! x 0.0) x)" {}]]]
    (assert (try (compiler/emit target [(read-string input)] options)
                 false
                 (catch clojure.lang.ExceptionInfo _ true))
            (str "Accepted invalid source " input))))

(defn regeneration-test [dir]
  ;; Exercise the command in a disposable tree, including paths with no final newline.
  (let [script "tools/projection/generate.clj"
        invoke #(p/shell {:dir dir :continue true :shutdown p/destroy :out :string :err :string}
                         "bb" script %)
        source "src/_common/projection.clj"
        targets (map first (projection.generate/outputs))]
    (doseq [name (concat [source script "tools/projection/compiler.clj"] targets)]
      (fs/create-dirs (fs/parent (fs/path dir name)))
      (fs/copy (path name) (fs/path dir name)))
    (doseq [name targets]
      (let [f (fs/file dir name)
            original (slurp f)]
        (spit f (str (projection.generate/replace-block original "stale\n") "\n// keep"))
        (let [result (invoke "--check")]
          (assert (and (not (zero? (:exit result))) (str/includes? (:err result) "Stale"))))
        (assert (zero? (:exit (p/shell {:dir dir :shutdown p/destroy :out :string} "bb" script))))
        (assert (= (str original "\n// keep") (slurp f)))))
    (assert (zero? (:exit (invoke "--check"))))))

(defn native [dir]
  (let [out #(str (fs/path dir %))
        code (transition)]
    (run {} "bb" (str (file "compile.clj")) (str (file "resolution.h.cjc")) (out "trial"))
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
        (module-tests (str dir))
        (regeneration-test (str dir))
        (native (str dir))
        (webgl (str dir)))
  (throw (ex-info "Usage: bb tools/projection/check.clj [c|glsl|native]" {})))
