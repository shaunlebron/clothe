(ns clothe.check
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clothe.compile :as compiler]
            [clothe.checks.java :as java-tests]
            [clothe.checks.scripts :as scripts]
            [clothe.checks.swift :as swift]
            [clothe.c :as c]
            [clothe.common :as common]
            [clothe.output :as output]
            [clothe.reader :as reader]
            [clothe.spec :as spec]
            [clothe.syntax :as syntax]
            [clothe.toc :as toc]))

(defn file [name] (fs/file spec/root name))

(defn read-forms [text & [kind]]
  (compiler/read-forms text (or kind :c)))

(defn fails? [f]
  (try (f) false (catch clojure.lang.ExceptionInfo _ true)))

;;——————————————————————————————————————————————————————————————————————————————
;; Markdown examples and fragment emission
;;——————————————————————————————————————————————————————————————————————————————

(defn example-output [dialect {:keys [context text]}]
  (if-not context
    (compiler/compile-source dialect text)
    (let [id (:id dialect)
          forms (reader/read-forms (assoc compiler/dialects id dialect) text id)
          target (:target dialect)]
      (assert (= 1 (count forms)) "Expected a single form")
      (binding [compiler/*dialect* dialect
                c/*ctx* {:target target :native? (:native? dialect) :functions {} :declared #{}}]
        ((case context "expression" compiler/expr "statement" compiler/statement) (first forms))))))

(defn check-label [path dialect {:keys [line role context text] :as block}]
  (let [expected (if (= role "output")
                   (output/comment-line dialect role)
                   (str ";; " role (when context (str " " context))))
        [label body] (str/split text #"\n" 2)]
    (when-not (= label expected)
      (throw (ex-info (str path ":" (inc line) " Expected " expected ", got " label) block)))
    (assoc block :text (or body ""))))

(defn spec-tests [dir]
  (let [intro "# Example\n\n```clojure\n## Ignored\n```\n\n"
        body "## Form\n\n### Form\n"
        contents "## Table of Contents\n\n- [Form](#form)\n  - [Form](#form-1)\n\n"
        updated (toc/refresh (str intro body))]
    (assert (= updated (str intro contents body)))
    (assert (= updated (toc/refresh updated)))
    (assert (= intro (toc/refresh (str intro contents)))))
  (let [path (fs/file dir "example.md")]
    (spit path "```clojure\n(throw (Exception.))\n```")
    (assert (empty? (spec/blocks path)))
    (spit path "```clojure input\n;; input expression\n42\n```")
    (assert (fails? #(check-label path nil (first (spec/blocks path)))))
    (doseq [bad ["```clojure input\n42" "```clojure input typo\nx\n```"
                 "```clojure implementation\n42\n```" "```c output expression\n42\n```"]]
      (spit path bad)
      (assert (fails? #(spec/blocks path)) bad)))
  (doseq [stem (concat ["DESIGN"] compiler/language-names)]
    (let [path (if (= stem "DESIGN") (file "DESIGN.md") (compiler/language-file (str stem ".md")))
          dialect (case stem
                    ("DESIGN" "_common" "_c_types" "_scripts") (compiler/dialect :c)
                    "_shader" (compiler/dialect :glsl)
                    "_markup" (compiler/dialect :plist)
                    (compiler/load-language stem))
          examples (mapv #(check-label path dialect %) (spec/blocks path))]
      (doseq [[input output] (partition-all 2 examples)]
        (let [where (str path ":" (:line input))]
          (assert (= ["input" "output"] [(:role input) (:role output)])
                  (str where " Expected an input/output pair"))
          (let [actual (try (example-output dialect input)
                            (catch Exception e
                              (throw (ex-info (str where " " (ex-message e)) input e))))]
            (assert (= (str/trim-newline (:text output)) (str/trim-newline actual))
                    (str where " Expected\n" (:text output) "Got\n" actual))))))))

(defn fragment-tests []
  (doseq [before ["" "\n" "\n\n"]
          after ["" "\n" "\n\n"]]
    (let [source (str "(def a 1)\n" before "(defn square: int [x: int] (* x x))\n" after "(def b 2)")
          expected (str "int a = 1;\n" before "int square(int x) {\n  return (x * x);\n}\n" after "int b = 2;\n")]
      (assert (= expected (compiler/compile-source (compiler/dialect :c) source)))))
  (assert (= "int a = 1;\n\nint b;\nint c;\n"
             (compiler/compile-source (compiler/dialect :c) "(def a 1)\n\n(def b c: int)")))
  (assert (= "let a = 1\n\nlet b = 2\nlet c = 3\n"
             (compiler/compile-source (compiler/load-language "swift")
                                      "(def a 1)\n\n(def b 2)\n(def c 3)")))
  (let [source "(def a: int\n  1)\n;; next declaration\n(def b 2)\n  \n\n(def c 3)"
        expected "int a = 1;\nint b = 2;\n\n\nint c = 3;\n"]
    (doseq [text [source (str/replace source "\n" "\r\n")]]
      (assert (= expected (compiler/compile-source (compiler/dialect :c) text)))
      (assert (= expected (compiler/emit :c (read-forms text :c) {})))))
  (let [spec (compiler/dialect :c)
        custom (-> spec
                   (assoc :id :other)
                   (assoc-in [:expressions 'plus] (common/binary "+"))
                   (assoc-in [:statements 'log] (fn [x] (str "print(" (compiler/expr x) ");"))))
        emit compiler/compile-source
        sample "(defn f: int [] (plus 1 #?(:c 2 :other 3)))"]
    (assert (str/includes? (emit custom sample) "return (1 + 3);"))
    (assert (str/includes? (emit spec sample) "return plus(1, 2);"))
    (assert (str/includes? (emit spec "(defn f: int [] (loop (recur 1)))")
                           "return loop(recur(1));"))
    (assert (str/includes? (emit custom "(defn f: void [] (log (plus 1 2)))") "print((1 + 2));"))
    (assert (str/includes? (emit spec "(defn f: int [] (get-in camera [->faces i .width]))")
                           "return camera->faces[i].width;"))
    (assert (str/includes? (emit spec "(defn f: int [] (cond ready (-> x inc) :else 0))")
                           "return (ready ? inc(x) : 0);"))
    (doseq [bad ["(plus 1)" "(when true (run))" "(set! x 1)" "(get-in x [])"
                 "(get-in x i)" "(var x (lookup)) x" "(if ready x)"]]
      (assert (fails? #(emit custom (str "(defn f: int [] " bad ")"))) bad))))

;;——————————————————————————————————————————————————————————————————————————————
;; Fragments in native hosts
;;——————————————————————————————————————————————————————————————————————————————

(defn host-test [dir id prelude main command]
  (let [config (compiler/language-file (str (name id) ".clj"))
        d (compiler/load-language (name id))
        source (fs/file dir (str "main." (name id)))
        exe (fs/file dir "check")
        input (fs/file dir "functions.clo")
        choose (some (fn [{:keys [role text]}]
                       (when (and (= role "input") (re-find #"\(defn choose[: ]" text)) text))
                     (spec/blocks (file "DESIGN.md")))
        latitude "(defn blend-latitude: real [y: real, blend: real]
                    (#?(:c const :swift let) lat: real (atan (sinh y)))
                    (mix lat y (max blend 0.0)))"]
    (assert choose)
    (spit input (str "(defn sum-squares: int [n: int]
                        (var total 0)
                        (dotimes [i n] (when (> i 0) (set! total (+ total (* i i)))))
                        total)
                      (defn loop-total: int []
                        (var total 0)
                        (dotimes [i 5 :when (not= i 2)
                                  j 5 :while (< j i)]
                          (set! total (+ total j 1)))
                        total)
                      (defn positive-root: double [x: double]
                        (sqrt (#?(:c fmax :swift max) x 0.0)))\n" choose))
    (let [sample (:out (p/shell {:out :string :shutdown p/destroy}
                                "bb" "--config" (str (file "bb.edn")) "compile" (str config) (str input)))]
      (assert (str/includes? sample (if (= id :c) "fmax(" "max(")))
      (assert (str/includes? sample "return sqrt("))
      (spit source (str prelude "\n" sample (compiler/compile-source d latitude)
                        (compiler/compile-source d "(defn width: int []
                                                    (set-in! camera [.faces (next-index) .width] 7)
                                                    (get-in camera [.faces 0 .width]))")
                        main)))
    (apply p/shell {:shutdown p/destroy} (concat command [(str source) "-o" (str exe)]))
    (p/shell {:shutdown p/destroy} (str exe))
    (println "Verified" (name id) "loops, reader conditionals and blend-latitude")))

(defn host-tests-fragments [dir]
  (host-test dir :c
    "#include <math.h>
     struct Face { int width; };
     struct Camera { struct Face faces[1]; } camera;
     int calls;
     int next_index(void) { ++calls; return 0; }
     typedef double real;
     #define max fmax
     double mix(double a, double b, double t) { return a + (b-a)*t; }"
    "int main(void) {
         return width() != 7 || calls != 1 || choose(2) != 4 || choose(-2) != 2 || sum_squares(4) != 14 ||
                loop_total() != 17 || sum_squares(-1) != 0 || positive_root(-1) != 0 ||
                fabs(blend_latitude(1, 0.5) - (atan(sinh(1.0)) + 1)/2) > 1e-12;
     }"
    ["clang" "-std=c11" "-Wall" "-Werror"])
  (host-test dir :swift
    "import Foundation
     struct Face { var width = 0 }
     struct Camera { var faces = [Face()] }
     var camera = Camera()
     var calls = 0
     func next_index() -> Int { calls += 1; return 0 }
     typealias real = Double
     func mix(_ a: real, _ b: real, _ t: real) -> real { a + (b-a)*t }"
    "precondition(width() == 7 && calls == 1)
     precondition(choose(x: 2) == 4 && choose(x: -2) == 2)
     precondition(loop_total() == 17)
     precondition(sum_squares(n: 4) == 14 && sum_squares(n: -1) == 0 && positive_root(x: -1) == 0)
     precondition(abs(blend_latitude(y: 1, blend: 0.5) - (atan(sinh(1.0)) + 1)/2) < 1e-12)"
    ["swiftc" "-warnings-as-errors" "-module-cache-path" (str (fs/path dir "cache"))]))

;;——————————————————————————————————————————————————————————————————————————————
;; File formats and modules
;;——————————————————————————————————————————————————————————————————————————————

(defn run [env & args]
  (apply p/shell {:shutdown p/destroy :extra-env env :out :string} (map str args)))

(defn replace! [source before after]
  (assert (str/includes? source before) (str "Missing reference: " before))
  (str/replace source before after))

(defn file-format-tests [dir]
  (let [source (fs/file dir "theme.css.clo")
        output (fs/file dir "theme.css")]
    (spit source "(ns theme.css {:outputs [:css]}) (@charset \"\\\"UTF-8\\\"\") (@layer theme)")
    (compiler/compile! source dir #{})
    (assert (= "@charset \"UTF-8\";\n/* Generated by Clothe */\n@layer theme;\n" (slurp output)))
    (compiler/compile! source dir #{"--check"}))
  (let [source (fs/file dir "pass.glsl.clo")
        output (fs/file dir "pass.glsl")
        header (fs/file dir "pass.h.clo")
        compile-file #(compiler/compile! %1 dir #{} %2)]
    (spit source "(ns pass.glsl {:outputs [:glsl]}) ##(version 300 es) (def uv: \"in vec2\")")
    (assert (fails? #(compile-file source {:guard "PASS_H"})))
    (spit output "#version 300 es\n// handwritten\n")
    (assert (fails? #(compile-file source {})))
    (assert (= "#version 300 es\n// handwritten\n" (slurp output)))
    (fs/delete output)
    (compile-file source {})
    (assert (= "#version 300 es\n// Generated by Clothe\nin vec2 uv;\n" (slurp output)))
    (compiler/compile! source dir #{"--check"})
    (spit header "(ns pass.h {:outputs [:h]}) (declare tick: int [])")
    (assert (fails? #(compile-file header {:guard "BAD-GUARD"})))
    (compile-file header {:guard "PASS_H"})
    (assert (= "/* Generated by Clothe */\n#ifndef PASS_H\n#define PASS_H\nint tick(void);\n#endif\n"
               (slurp (fs/file dir "pass.h"))))
    (compile-file header {})
    (assert (= "// Generated by Clothe\n#pragma once\nint tick(void);\n" (slurp (fs/file dir "pass.h"))))))

(def plist-header
  "[?xml {:version \"1.0\" :encoding \"UTF-8\"}]
   [!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\"
    \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\"]\n")

(defn plist-source [body]
  (str plist-header "[plist {:version \"1.0\"} " body "]"))

(defn sibling-spacing-tests []
  (let [swift (compiler/load-language "swift")
        emit #(compiler/compile-source (if (= %1 :swift) swift (compiler/dialect %1)) %2)]
    (doseq [[languages source]
            [[[:c :cpp :m :mm :h :glsl :metal] "(defn f: void [] (a)| (b))"]
             [[:swift :js :lua :py] "(defn f [] (a)| (b))"]
             [[:java :cs] "(defclass A (f: void [] (a)| (b))| (g: void []))"]
             [[:css] "[@media print [a {:color \"red\"| :margin 1}]| [b {:color \"blue\"}]]"]
             [[:html] "[script (a)| (b)]| [p \"hello\"]"]
             [[:plist :mobileconfig] (plist-source "{:a [true| false| 1]| :b 2}")]]
            language languages
            n [0 1 2]]
      (let [separator (apply str (repeat (inc n) "\n"))
            code (emit language (str/replace source "|" separator))
            gaps (re-seq #"\n{2,}" code)]
        (assert (= gaps (when (pos? n) (repeat (count (re-seq #"\|" source)) separator)))
                (str language " " (pr-str code)))
        (assert (not (re-find #"(?m)^ +$" code)) code)))
    (assert (= "#if FAST\nvoid a(void);\n\nvoid b(void);\n#else\nvoid c(void);\n#endif\n"
               (emit :c "##(if FAST (do (declare a: void [])\n\n(declare b: void [])) (declare c: void []))")))
    (assert (= "int f(void) {\n  a();\n\n  return 1;\n}\n"
               (emit :c "(defn f: int [] (a)\n\n1)")))))

(defn plist-tests []
  (let [emit #(compiler/compile-source (compiler/dialect %1) %2)
        source (plist-source "{:com.example [true false 12 -1.5 \"<&>\"]}")
        xml (emit :plist source)]
    (assert (= xml (emit :mobileconfig source)))
    (doseq [part ["<key>com.example</key>" "<array>" "<true/>" "<false/>"
                  "<integer>12</integer>" "<real>-1.5</real>" "<string>&lt;&amp;&gt;</string>"]]
      (assert (str/includes? xml part) part))
    (doseq [[before after] [[plist-header ""] ["UTF-8" "UTF-16"] ["PUBLIC" "SYSTEM"]
                            ["PLIST 1.0" "PLIST 2.0"] ["apple.com" "example.org"]
                            ["[?xml" "[:?xml"] ["[!DOCTYPE" "[:!DOCTYPE"]
                            ["[plist" "[:plist"] ["[plist" "[other"] ["[plist {:version \"1.0\"}" "[plist {}"]]]
      (assert (fails? #(emit :plist (replace! source before after))) before))
    (doseq [bad ["" "1 2" "nil" ":word" "0xff" "{1 true}" "{:a 1 \"a\" 2}" "\"\\u0000\""]]
      (assert (fails? #(emit :plist (plist-source bad))) bad))
    (assert (fails? #(emit :plist (str source " []"))))
    (assert (fails? #(emit :html source)))
    (let [branches (str "#?@(:plist [" (plist-source "1") "] :mobileconfig ["
                        (plist-source "2") "] :js [(log)])")]
      (assert (= (emit :plist (plist-source "1")) (emit :plist branches)))
      (assert (= (emit :mobileconfig (plist-source "2")) (emit :mobileconfig branches)))
      (assert (= '[(log)] (read-forms branches :js))))))

(defn module-tests [dir]
  (let [source (fs/file dir "camera.clo")
        out (fs/path dir "generated")
        compile-file #(p/shell {:continue true :shutdown p/destroy :out :string :err :string}
                               "bb" "--config" (str (file "bb.edn")) "compile" (str %) (str out))
        invoke #(compile-file source)
        function "(defn half-angle: float [x: float] (* x 0.5))"
        module (str "(ns flex.camera {:outputs [:h :c :cpp :m :mm :glsl :metal]})\n" function)]
    (doseq [bad [""
                 "(ns flex.camera {:outputs []})"
                 "(ns flex.camera {:outputs [:c :c]})"
                 "(ns flex.camera {:outputs [:unknown]})"
                 "(ns flex.camera {:outputs [:c]})"
                 "(ns flex.camera.c {:outputs [:c :glsl]})"]]
      (spit source (str bad "\n" function))
      (assert (not (zero? (:exit (invoke)))))
      (assert (not (fs/exists? out))))
    (let [single (fs/file dir "camera.c.clo")]
      (doseq [bad ["(ns flex.camera {:outputs [:c]})"
                   "(ns flex.camera.c {:outputs [:c] :fn-prefix \"bad\"})"
                   "(ns flex.camera.c {:outputs [:c]}) (def :static x: int) (def :static x: float)"
                   "(ns flex.camera.c {:outputs [:c]}) (def :static x: int) (defn g: int [x: int] x)"
                   "(ns flex.camera.cpp {:outputs [:c]})"
                   "(ns flex.camera.cpp {:outputs [:cpp]})"
                   "(ns flex.camera {:outputs [:c :glsl]})"]]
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
    (let [header (fs/file out "camera.h")
          current (slurp header)]
      (doseq [legacy ["tools/clothe/compile.clj" "tools/projection/compile.clj"]]
        (spit header (replace! current "Generated by Clothe" (str "Generated by " legacy)))
        (assert (zero? (:exit (invoke))))
        (assert (= current (slurp header)))))
    (doseq [kind (keys compiler/dialects) :let [suffix (syntax/suffix kind)]]
      (let [single (fs/file dir (str "camera" suffix ".clo"))]
        (spit single (str "(ns flex.camera" suffix " {:outputs [" kind "]})\n"
                          (case kind
                            (:plist :mobileconfig) (plist-source "{:Name \"Example\"}")
                            :html "[!DOCTYPE html] [html [body [script (log 1)]]]"
                            :css "[body {:margin 0}]"
                            :swift "(defn half-angle: Float [x: Float] (* x 0.5))"
                            (:lua :py :js) "(defn half-angle [x] (* x 0.5))"
                            (:java :cs) "(defclass Camera (HalfAngle: float [x: float] (return (* x 0.5f))))"
                            function)))
        ;; The multi-output fixture above already generated the C-family files.
        (when (#{:lua :py :js :cs :java :swift :css :html :plist :mobileconfig} kind) (assert (zero? (:exit (compile-file single)))))
        (let [result (compile-file single)]
          (assert (and (zero? (:exit result)) (empty? (:out result))) (select-keys result [:out :err])))))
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

;;——————————————————————————————————————————————————————————————————————————————
;; Native blocks and member access
;;——————————————————————————————————————————————————————————————————————————————

(defn native-block-tests [dir]
  (let [src (fs/file dir "blocks.h.clo")
        out (fs/path dir "blocks")
        header (fs/file out "blocks.h")
        module "(ns flex.blocks.h {:outputs [:h]})\n"
        invoke (fn [& flags]
                 (apply p/shell {:continue true :shutdown p/destroy :out :string :err :string}
                        "bb" "--config" (str (file "bb.edn")) "compile" (concat flags [(str src) (str out)])))]
    (spit src (str module "(defn f: int [size: int]\n  (set! size)\n  size)"))
    (let [{:keys [exit err]} (invoke)]
      (assert (and (pos? exit) (str/includes? err "blocks.h.clo:3:3:")
                   (str/includes? err "Expected assignment target and value")
                   (str/includes? err "(set! size)\n  ^")
                   (not (fs/exists? header))) err))
    (spit src (str module
                   "(defn count-up: int [limit: int]
                      (var i 0)
                      (var seen 0)
                      (while (< i limit)
                        (set! i (+ i 1))
                        (when (< i 2) (continue))
                        (do (const step: int 1) (set! seen (+ seen step)))
                        (when (< 4 seen) (break)))
                      (if (< seen limit) seen limit))
                    (defn active-frame: bool [n: unsigned]
                      (and (>= n 12) (<= n 20) (not= n 16)))
                    (defn choose: int [n: int]
                      (var value 0)
                      (case n
                        0 (set! value 1)
                        1, 4 (do (var x 2) (set! value x))
                        (set! value 3))
                      value)
                    (defn grid: int []
                      (var total: int 0)
                      (dotimes [i 2 j 3 k 4]
                        (when (< k 1) (continue))
                        (when (> k 2) (break))
                        (set! total (+ total 1))
                        (set! total (+ total k)))
                      total)
                    (defn twice: int [n: int]
                      (var x 1)
                      (while (< x n) (set! x (* 2 x)))
                      x)"))
    (assert (pos? (:exit (invoke "--check"))))
    (assert (not (fs/exists? out)))
    (let [result (invoke "--debug")]
      (assert (zero? (:exit result)) (:err result)))
    (assert (not (str/includes? (slurp header) "#include")))
    (assert (str/includes? (slurp header) (str "#line 5 \"" src "\"")))
    (let [line (inc (count (take-while #(not (str/includes? % "dotimes")) (str/split-lines (slurp src)))))]
      (assert (= 3 (count (filter #(= % (str "#line " line " \"" src "\""))
                                  (str/split-lines (slurp header)))))))
    (assert (zero? (:exit (invoke "--debug" "--check"))))
    (let [original (slurp src)
          snapshot (slurp header)
          mtime (fs/last-modified-time header)]
      (assert (zero? (:exit (invoke "--debug"))))
      (assert (= mtime (fs/last-modified-time header)))
      (spit src (replace! original "step: int 1" "step: int 2"))
      (let [{:keys [exit err]} (invoke "--check" "--debug")]
        (assert (and (pos? exit) (str/includes? err "Stale") (= snapshot (slurp header))) err))
      (spit src original))
    (let [client (fs/file dir "blocks.c")]
      (spit client "#include <stdbool.h>\n#include \"blocks/blocks.h\"\nint main(void) {
          if (!active_frame(12) || active_frame(16) || active_frame(21)) return 1;
          return choose(0) != 1 || choose(1) != 2 || choose(4) != 2 || choose(2) != 3 ||
                 grid() != 30 || count_up(0) != 0 || count_up(3) != 2 || count_up(8) != 5 || twice(5) != 8;
        }")
      (doseq [lang ["c" "c++"]]
        (let [exe (str (fs/path dir (str "check-" lang)))]
          (run {} "clang" "-x" lang "-Wall" "-Werror" "-g" (str client) "-o" exe)
          (run {} exe))))))

(defn member-tests [dir]
  (let [source (fs/file dir "fields.h.clo")
        client (fs/file dir "fields.c")
        compile-body
        (fn [body]
          (spit source (str "(ns fields.h {:outputs [:h]})\n"
                            "(defn update-sample: int [p: (> sample struct *)]\n" body ")"))
          (let [module (compiler/read-module (slurp source))
                options {:standalone true :debug-file source}
                code (:code (first (compiler/compile-module module source options)))]
            (spit client (str "struct sample { struct { int last_ms; } pos; const int fixed; struct { int x; } points[2]; };\n"
                              "extern const int host_table[2][2], fixed_global;\n"
                              "extern int known(int); extern int (*handlers[])(int);\n"
                              "static int calls, indices;\n"
                              "int next_index(void) { ++indices; return 1; }\n"
                              "struct sample *fetch(struct sample *p) { ++calls; return p; }\n"
                              code "\nint main(void) { struct sample p = {{3}, 0, {{0},{0}}};"
                              " return update_sample(&p) != 4 || calls != 1 || indices != 1 || p.pos.last_ms != 4 || p.points[1].x != 4; }"))))]
    ;; The explicit selector forms must emit the same code as direct access.
    (compile-body "(var old: int (get p->pos .last-ms))
                   (set! p->pos .last-ms (+ old 1))
                   (set-in! (fetch p) [->points (next-index) .x] p->pos.last-ms)
                   (get-in p [->points 1 .x])")
    (let [explicit (slurp client)]
      (compile-body "(var old: int p->pos.last-ms)
                     (set! p->pos.last-ms (+ old 1))
                     (set-in! (fetch p) [->points (next-index) .x] p->pos.last-ms)
                     (get-in p->points [1 .x])")
      (assert (= explicit (slurp client))))
    (doseq [lang ["c" "c++"]]
      (let [exe (str (fs/path dir "members"))]
        (run {} "clang" "-x" lang "-Wall" "-Werror" (str client) "-o" exe)
        (run {} exe)))
    ;; Native names, including references outside a block, are resolved by Clang.
    (doseq [bad ["missing" "(set! missing 1)\n0" "(set! fixed-global 1)\n0"
                 "(missing.update 1)" "(call handlers 0 missing)" "(known bad-argument)"
                 "(dotimes [i 1 j 2] (break)) j"
                 "(dotimes [i 1] (var sampled: int 0)) sampled"
                 "(dotimes [i 2] (continue)) i"
                 "(if (< 1 2) (var i: int 1) (var i: int 2)) i"
                 "(while (< 0 1) (var i: int 0) (break)) i"
                 "p->missing" "p.pos.last-ms" "(misspelled p)" "(fetch p p)" "(set! p->fixed 1)\n0"
                 "(get missing-table 0)" "(get-in host-table [0 1 2])"
                 "(set-in! host-table [0 1] 2)\n0"]]
      (compile-body bad)
      (doseq [lang ["c" "c++"]]
        (let [{:keys [exit err]} (p/shell {:continue true :err :string :shutdown p/destroy}
                                         "clang" "-x" lang "-fsyntax-only" (str client))]
          (assert (and (pos? exit) (str/includes? err "fields.h.clo:3:")) err))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Native calls and declarations
;;——————————————————————————————————————————————————————————————————————————————

(defn native-call-tests [dir]
  (let [source (fs/file dir "calls.h.clo")
        client (fs/file dir "calls.c")
        header (fs/file dir "native.h")
        exe (str (fs/path dir "calls"))]
    ;; The target compiler owns the spelling. Clothe still owns names and array bounds.
    (let [module (compiler/read-module
                   "(ns example.glsl {:outputs [:glsl]})
                    (def uv: \"in vec2\")
                    (def colors: [\"uniform vec4\" 8])
                    (def color: \"layout(location = 0) out highp vec4\")
                    (defn tint: void [value: \"inout vec4\"]
                      (set! value (* value uv.x)))
                    (defn main: void []
                      (set! color (get colors 0)))")
          code (:code (first (compiler/compile-module module "example.glsl.clo" {:standalone true})))]
      (spit (fs/file dir "interface.glsl") code)
      (doseq [line ["in vec2 uv;" "uniform vec4 colors[8];" "layout(location = 0) out highp vec4 color;"
                    "void tint(inout vec4 value)" "void main()" "color = colors[0];"]]
        (assert (str/includes? code line) code)))
    (let [code (compiler/emit :c (read-forms
                                   "(def table: [\"unsigned long\" 4])
                                    (defn read-value: \"unsigned long\" [n: \"unsigned int\"]
                                      (var result: \"unsigned long\" (get table n))
                                      result)") {})]
      (spit client code)
      (doseq [lang ["c" "c++" "objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-Werror" "-fsyntax-only" client)))
    ;; Header-defined inline variables share one address across translation units.
    (assert (= "namespace parts {\n#include \"mesh.h\"\n}\n"
               (compiler/emit :cpp (read-forms "(cpp/namespace parts ##(include \"mesh.h\"))") {})))
    (let [writer (fs/file dir "writer.cpp")
          module (compiler/read-module
                   "(ns example.h {:outputs [:h]})
                    (cpp/namespace shared
                      (def :inline scale 1.0)
                      (defn :static :inline store: void [x: double] (set! scale x)))")]
      (spit header (:code (first (compiler/compile-module module "example.h.clo" {:standalone true}))))
      (spit writer "#include \"native.h\"\nvoid update() { shared::store(3.5); }")
      (spit client "#include \"native.h\"\nvoid update();
int main() { update(); return shared::scale != 3.5; }")
      (run {} "clang++" "-std=c++17" "-x" "c++" (str writer) (str client) "-o" exe)
      (run {} exe))
    ;; Compare both type spellings and ask C++ to verify the resulting
    ;; declarators independently. Expression threading still adds one.
    (let [emit #(compiler/emit :cpp (read-forms %) {})
          fields ["(> float * const [2])" "(> float const * [2])"
                  "(> float [4 2] *)" "(> char const **)" "(> (fn: void [int]) *)"
                  "(> (std::vector int) *)" "(> Item const *)"]
          nested ["[(const (* float)) 2]" "[(* (const float)) 2]"
                  "(* [float 4 2])" "(** (const char))" "(* (fn: void [int]))"
                  "(* (std::vector int))" "(* (const Item))"]
          record #(str "(defstruct Test [" (str/join ", " (map (fn [n t] (str n " : " t))
                                                               '[fixed values rows names cb items item] %)) "])")
          code (emit (record fields))]
      (assert (= code (emit (record nested))))
      (assert (= code (emit (record (assoc fields 0 "(> float* const [2])")))))
      (assert (= (emit "(defn borrow: float* [v: View&, p: float*] p)")
                 (emit "(defn borrow: (* float) [v: (& View), p: (* float)] p)")))
      (assert (= (emit "(defn rows: char** [p: char***] *p)")
                 (emit "(defn rows: (** char) [p: (*** char)] *p)")))
      (assert (= (emit "(defstruct Slots [values: (> void** [2])])")
                 (emit "(defstruct Slots [values: [(** void) 2]])")))
      (spit client (str "#include <type_traits>
#include <vector>
using Item = int;
" code "
static_assert(std::is_same_v<decltype(Test::fixed), float *const[2]>);
static_assert(std::is_same_v<decltype(Test::values), const float *[2]>);
static_assert(std::is_same_v<decltype(Test::rows), float (*)[4][2]>);
static_assert(std::is_same_v<decltype(Test::names), const char **>);
static_assert(std::is_same_v<decltype(Test::cb), void (*)(int)>);
static_assert(std::is_same_v<decltype(Test::items), std::vector<int> *>);
static_assert(std::is_same_v<decltype(Test::item), const Item *>);
" (emit "(defn step: int [p: (> int const *)] (-> (get p 0) (+ 1)))
         (defn main: int []
           (var xs: (> int const [2]) [1 2])
           (if (> (step (cast xs : (> int const *))) 1) 0 1))")))
      (run {} "clang++" "-x" "c++" "-std=c++17" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; Qualify the chosen type layer. Clang checks the emitted declarators.
    (let [emit #(compiler/emit :cpp (read-forms %) {})
          code (emit "(typedef Count: unsigned)
                      (def :static limit: (const Count) 7)
                      (def :extern samples: (const [Count 2]))
                      (defstruct Slots [fixed: (> Count * const)
                                        input: (> Count const *)
                                        row: (> Count [2] * const)
                                        cb: (> (fn: int []) * const)])
                      (defn copy: Count [source: (> (std::vector Count) const &)]
                        (var n: (const Count) (get source 0))
                        (const m: Count n) m)")]
      (assert (= (emit "(def :static :const limit: Count 7)")
                 (emit "(def :static limit: (const Count) 7)")))
      (assert (= (emit "(def :extern samples: [(const Count) 2])")
                 (emit "(def :extern samples: (const [Count 2]))")))
      (let [locals (emit "(defn f: void [] (var a: [(const int) 3]) (var i: (const int)))")]
        (assert (str/includes? locals "const int a[3];"))
        (assert (str/includes? locals "const int i;")))
      (doseq [target [:glsl :metal]]
        (let [forms (read-forms "(defn f: float [x: float] (var y: (const float) x) y)")]
          (assert (str/includes? (compiler/emit target forms {}) "const float y = x;"))))
      (spit client (str "#include <type_traits>
#include <vector>
" code "
static_assert(std::is_same_v<decltype(limit), const Count>);
static_assert(std::is_same_v<decltype(samples), const Count[2]>);
static_assert(std::is_same_v<decltype(Slots::fixed), Count *const>);
static_assert(std::is_same_v<decltype(Slots::input), const Count *>);
static_assert(std::is_same_v<decltype(Slots::row), Count (*const)[2]>);
static_assert(std::is_same_v<decltype(Slots::cb), int (*const)()>);
int main() { return copy({limit}) != 7; }"))
      (run {} "clang++" "-x" "c++" "-std=c++17" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; The Win64 code has no SDK headers. Clang checks the import and
    ;; wide literal while the preprocessor chooses the active header.
    (let [forms (read-forms
                  "##(include :<> \"stdint.h\")
                   @(__declspec dllimport)
                   (declare loadData: int [name: (* (const uint16_t))])
                   ##(if SKIP
                       ##(include \"missing.h\")
                       ##(when ACTIVE ##(include \"path.h\")))
                   (defn readData: int [] (loadData L\"flex.dat\"))")
          code (compiler/emit :c forms {:include-paths {"path.h" "config.h"}})]
      (assert (str/includes? code "__declspec(dllimport) int loadData"))
      (assert (str/includes? code "L\"flex.dat\""))
      (spit (fs/file dir "config.h") "#define LOADED 1\n")
      (spit client (str code "\n#ifndef LOADED\n#error missing config\n#endif\n"))
      (run {} "clang" "-target" "x86_64-pc-windows-msvc" "-DACTIVE=1" "-ffreestanding"
           "-Werror" "-fsyntax-only" (str client)))
    ;; The Unity interface ID spans the full unsigned range.
    (let [forms (read-forms
                  "(defn main: int []
                     (var high 0x992C8EAEA95811E5ULL)
                     (verify high 18446744073709551615ULL))")
          code (compiler/emit :c forms {})]
      (assert (str/includes? code "unsigned long long high = 0x992C8EAEA95811E5ULL;"))
      (spit client (str "#include <stdint.h>
static int verify(uint64_t high, uint64_t mask) {
    return high != UINT64_C(0x992C8EAEA95811E5) || mask != UINT64_MAX;
}
" code))
      (run {} "clang" "-std=c99" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; Source stores the camera for the current render thread.
    (let [forms (read-forms
                  "(def :static :_Thread_local current: int)
                   (defn advance: int []
                     (set! current (+ current 1))
                     current)")
          code (compiler/emit :c forms {})]
      (assert (str/includes? code "static _Thread_local int current;"))
      (spit client (str "#include <pthread.h>\n#include <assert.h>\n" code "
static void *worker(void *unused) { assert(advance() == 1); return NULL; }
int main(void) {
    pthread_t t;
    assert(advance() == 1);
    assert(!pthread_create(&t, NULL, worker, NULL));
    assert(!pthread_join(t, NULL));
    return advance() != 2;
}
"))
      (run {} "clang" "-std=c11" "-pthread" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; Local and search-path headers can have the same basename.
    (let [headers (fs/create-dirs (fs/path dir "headers"))
          forms (read-forms
                  "##(include \"choice.h\")
                   ##(include :<> \"choice.h\" :refer [SYSTEM_VALUE])
                   (defn main: int []
                     (if (and (< LOCAL_VALUE 2) (> SYSTEM_VALUE 2)) 0 1))")
          code (compiler/emit :c forms {:include-paths {"choice.h" "local.h"}})]
      (spit (fs/file dir "local.h") "#define LOCAL_VALUE 1\n")
      (spit (fs/file dir "choice.h") "#error shadowed system header\n")
      (spit (fs/file headers "choice.h") "#define SYSTEM_VALUE 3\n")
      (spit client code)
      (run {} "clang" "-I" (str headers) (str client) "-o" exe)
      (run {} exe))
    ;; Repeated imports must work even for headers without guards.
    (let [forms (read-forms
                  "##(import \"choice.h\")
                   ##(import \"choice.h\")
                   ##(import :<> \"once.h\" :refer [Once])
                   ##(import :<> \"once.h\")
                   (defn size: int [] 1)")
          code (compiler/emit :c forms {:include-paths {"choice.h" "local.h" "once.h" "wrong.h"}})]
      (assert (str/includes? code "#import \"local.h\""))
      (assert (str/includes? code "#import <once.h>"))
      (spit (fs/file dir "local.h") "struct Local { int x; };\n")
      (spit (fs/file dir "headers" "once.h") "struct Once { int x; };\n")
      (spit client code)
      (doseq [lang ["objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-I" (str (fs/path dir "headers")) "-fsyntax-only" (str client))))
    (spit header "#define OFFSET 2
static int count;
static const unsigned short sample_table[1][2] = {{0, 2}};
static int results[1];
static int next_value(void) { return ++count; }
static int active(void) { return count == 1; }
static void increment(int x) { count += x; }
static int current(void) { return count; }
struct callbacks { void (*update)(int); int (*read_count)(void); };
struct options { struct callbacks *hooks; void (*complete)(int); };
static struct callbacks items[] = {{increment, current}};
static struct callbacks *host_hooks = items;
static void (*handlers[])(int) = {increment};
static int receivers, indices, arguments;
static struct callbacks *fetch(void) { ++receivers; return items; }
static int next_index(void) { ++indices; return 0; }
static int argument(void) { ++arguments; return 16; }")
    (spit source "(ns calls.h {:outputs [:h]})
##(include :<> \"math.h\")
##(include \"native.h\")
(defn update-camera: void [i: int] (increment i))
(defn shadow: int [count: int] count)
(defn globals: int []
  (set! count 1)
  (host-hooks->update count)
  (call handlers 0 count)
  (+ (shadow 3) count))
(defn run-test: int []
  (var distance: float (sqrtf 9f))
  (var first: int (next-value))
  (when (and (active) (= first 1)) (update-camera (+ first OFFSET)))
  (increment (int distance))
  (set! results 0 (get-in sample-table [0 1]))
  (+ (current) (get results 0)))
(defn callbacks: int [options: (struct options), cam: (> callbacks struct *)]
  (options.complete 1)
  (cam->update 2)
  (call handlers (next-index) 4)
  (call-in items [0 .update] 8)
  (call-in (fetch) [(next-index) .update] (argument))
  (call (fetch) ->update 32)
  (var before: int (options.hooks->read-count))
  (+ before (call-in items [0 .read-count]) (call (fetch) ->read-count)))")
    (run {} "bb" "--config" (str (file "bb.edn")) "compile" (str source) dir)
    (assert (= 1 (count (re-seq #"#include <math\.h>" (slurp (fs/file dir "calls.h"))))))
    (spit client "#include \"calls.h\"
int main(void) {
  struct options options = {items, increment};
  if (run_test() != 9) return 1;
  if (globals() != 7 || count != 4) return 3;
  count = 0;
  if (callbacks(options, items) != 3 * 63) return 2;
  return receivers != 3 || indices != 2 || arguments != 1;
}")
    (doseq [lang ["c" "c++" "objective-c" "objective-c++"]]
      (run {} "clang" "-x" lang "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    (let [forms (read-forms
                  "(using Rows: (std::array Row 2))
                   (using Samples: (std::vector (* (const Sample))))
                   (using Item: Samples::value_type)
                   (using Adjust: (* (fn: int [int])))
                   (def :static slots: [(std::unique_ptr Sample) 2])
                   (def :static pairs: [<std::array <Box int> 2> 3])
                   (defn store: int [i: int]
                     (var slot: (& (std::unique_ptr Sample)) (get slots i))
                     (slot.reset (cpp/new Sample))
                     (var items: Samples)
                     (items.insert (items.end) (init : (std::initializer_list Item) (slot.get)))
                     (set-in! pairs [0 i ._data] (get-in items [0 ->count]))
                     (get-in pairs [0 i ._data]))
                   (defn limit: int [value: int] (<std::clamp int> value 2 64))
                   (defn apply-limit: void [state: (& Status)]
                     (var value: Sample)
                     (sample-api::set-value (limit value.count))
                     (set! state.result (sample-api::result)))
                   (defn write-first: void [rows: (& Rows)]
                     (var row: (& Row) (get rows 0))
                     (set! row.count 7))
                   (defn read-first: int [rows: (& (const Rows))]
                     (get-in rows [0 .count]))
                   (defn add-values: int [rows: (& (const Rows))]
                     (var sum 0)
                     (doseq [row: (& (const Row)), rows
                             value: int, (row.items)]
                       (when (= value 0) (continue))
                       (set! sum (+ sum value)))
                     sum)
                   (defn result: int []
                     (var state: Status)
                     (apply-limit state)
                     state.result)" :cpp)]
      (spit client (str "#include <algorithm>
#include <array>
#include <memory>
#include <vector>
template<class T> struct Box { T _data; };
namespace sample_api {
  int v;
  void set_value(int i) { v=i; }
  int result() { return v; }
}
struct Status { int result; };
struct Sample { int count = 65; };
static int calls;
struct Row {
  int count = 0;
  std::array<int,3> items() const { ++calls; return {1,0,2}; }
};
"
                        (compiler/emit :cpp forms {})
                        "int main() {
  Rows rows{};
  write_first(rows);
  Adjust adjust = limit;
  return adjust(99) != 64 || store(1) != 65 || read_first(rows) != 7 || result() != 64 || add_values(Rows{}) != 6 || calls != 2;
}"))
      (run {} "clang++" "-x" "c++" "-std=c++17" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    (let [forms (read-forms
                  "(def :static total: int)
                   (defn probe: int [offset: int]
                     (run-now
                       (fn: void []
                         (when (< offset 0) (return))
                         (set! total
                           (transform (fn: int [n: int] (+ n offset))))))
                     total)")
          code (compiler/emit :m forms {})]
      (spit client (str "static void run_now(void (^action)(void)) { action(); }
static int transform(int (^f)(int)) { return f(3); }
" code "
int main(void) { return probe(4) != 7 || probe(-1) != 7; }
"))
      (doseq [lang ["objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-fblocks" "-Wall" "-Werror" (str client) "-o" exe)
        (run {} exe)))
    ;; The header calls an earlier function. Its C++ object must be ready
    ;; before the later initializer runs, even with optimizations enabled.
    (let [forms (read-forms
                  "(defn backendReady: int [] 7)
                   ##(include \"worker.h\")
                   (def :static installed: int (install))
                   (defn await-ready: bool [required: int]
                     (var guard: Guard (Guard mutex))
                     (signalReady.wait_for guard (std::chrono::milliseconds 2)
                       (fn: bool [] (= received required))))")
          code (compiler/emit :cpp forms {})]
      (spit (fs/file dir "worker.h")
            "#include <condition_variable>
#include <mutex>
struct Registry { int value; Registry() : value(backendReady()) {} };
static Registry registry;
static int install() { return registry.value; }
using Guard = std::unique_lock<std::mutex>;
static std::mutex mutex;
static std::condition_variable signalReady;
static int received;
")
      (spit client (str code "
int main() {
    if (installed != 7 || await_ready(1)) return 1;
    received = 1;
    return !await_ready(1);
}
"))
      (run {} "clang++" "-x" "c++" "-std=c++17" "-O2" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; A C caller can reach a C++ export. Assigning through an ARC slot
    ;; keeps the object alive until the last strong owner clears it.
    (let [forms (read-forms
                  "(using ObjectSlot: (* (objc/strong id)))
                   (defn store: void [slot: ObjectSlot, value: id]
                     (set! *slot value))
                   (defn :extern \"C\" probe: int [] (checkSlot))")
          code (compiler/emit :mm forms {})
          caller (fs/file dir "caller.c")
          object (fs/file dir "caller.o")]
      (assert (str/includes? code "using ObjectSlot = id __strong *;"))
      (spit caller "int probe(void);\nint main(void) { return probe(); }\n")
      (spit client (str "#import <Foundation/Foundation.h>\nstatic int checkSlot();\n" code "
static int checkSlot() {
    __weak id observed;
    id owner = nil;
    @autoreleasepool {
        NSObject *obj = [NSObject new];
        observed = obj;
        store(&owner, obj);
    }
    if (!observed) return 1;
    store(&owner, nil);
    return observed != nil;
}
"))
      (run {} "clang" "-c" (str caller) "-o" (str object))
      (run {} "clang++" "-x" "objective-c++" "-std=c++17" "-fobjc-arc" "-framework" "Foundation"
           "-Wall" "-Werror" (str client) "-x" "none" (str object) "-o" exe)
      (run {} exe))
    ;; A worker borrows its encoder and sees only its own command state.
    (let [forms (read-forms
                  "(defstruct Pass [encoder: (objc/unsafe-unretained id), serial: unsigned])
                   (def :static :thread_local state: Pass)
                   (def :static :thread_local writer: (objc/unsafe-unretained id))
                   (defn remember: void [encoder: id, count: unsigned]
                     (var bytes: [char CAPACITY])
                     (set! writer encoder)
                     (set! state.encoder encoder)
                     (dotimes [i: unsigned, count]
                       (set! bytes i (cast i : char))
                       (set! state.serial (+ state.serial 1)))
                     (consume bytes))")
          code (compiler/emit :mm forms {})]
      (assert (str/includes? code "static thread_local __unsafe_unretained id writer;"))
      (assert (str/includes? code "__unsafe_unretained id encoder;"))
      (spit client (str "#import <Foundation/Foundation.h>
#include <thread>
#include <cassert>
enum { CAPACITY = 4 };
static void consume(char *p) { assert(p[1] == 1); }
" code "
int main() {
    __weak NSObject *observed;
    @autoreleasepool {
        NSObject *owner = [NSObject new];
        observed = owner;
        remember(owner, 2);
        std::thread worker([] {
            assert(!writer && !state.encoder && !state.serial);
            remember(nil, 3);
            assert(state.serial == 3);
        });
        worker.join();
        assert(state.serial == 2 && writer == owner && state.encoder == owner);
    }
    assert(!observed);
}
"))
      (run {} "clang++" "-x" "objective-c++" "-std=c++17" "-fobjc-arc" "-framework" "Foundation"
           "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; Combined and split class declarations share the same instance methods.
    (let [emit #(compiler/emit :m (read-forms % :m) {})
          methods "(setNumber: void [n: int] (set! self->number n))
                   (number: int [] number)"
          proxy (emit (str "(objc/deftype Counter: NSObject [number: int] " methods ")"))
          split (emit (str "(objc/interface Counter: NSObject [number: int])
                            (objc/implementation Counter " methods ")"))
          marker (emit "(declare :static marker: void [])
                        @(__attribute__ used noinline)
                        (defn :static marker: void []
                          (__asm__ :volatile \"\\n\"))")]
      (assert (= split proxy))
      (assert (str/includes? marker "__attribute__((used, noinline))"))
      (assert (str/includes? marker "__asm__ volatile(\"\\n\")"))
      (spit client (str "#import <Foundation/Foundation.h>\n" marker proxy "
int main(void) {
    Counter *counter = [Counter new];
    [counter setNumber:7];
    marker();
    return [counter number] != 7;
}"))
      (run {} "clang" "-x" "objective-c" "-fobjc-arc" "-framework" "Foundation"
           "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    ;; A saved block must not extend the lifetime of the window or layer.
    (let [forms (read-forms
                  "(def :static observed: (objc/weak id))
                   (defn watch: void [owner: NSObject*]
                     (objc/synchronized (lockFor owner)
                       (set! observed (cast owner : id)))
                     (var :static window: (objc/weak (* NSObject)))
                     (set! window owner)
                     (var weak-owner: (objc/weak (* NSObject)) window)
                     (save (fn: id []
                             (when (not= window weak-owner) (return observed))
                             (cast weak-owner : id))))")
          code (compiler/emit :m forms {})]
      (spit client (str "#import <Foundation/Foundation.h>
static int locks;
static id lockFor(id obj) { ++locks; return obj; }
static id (^saved)(void);
static void save(id (^callback)(void)) { saved = callback; }
" code "
int main(void) {
    @autoreleasepool {
        NSObject *owner = [NSObject new];
        watch(owner);
        if (locks != 1 || saved() != owner || observed != owner) return 1;
    }
    return saved() != nil || observed != nil;
}
"))
      (doseq [[compiler lang] [["clang" "objective-c"] ["clang++" "objective-c++"]]]
        (run {} compiler "-x" lang "-fobjc-arc" "-framework" "Foundation"
             "-Wall" "-Werror" (str client) "-o" exe)
        (run {} exe)))
    (let [forms (read-forms
                  "(defn countMethod: SEL [] #[:count])
                   (defn setCountMethod: SEL [] #[:count _])
                   (defn bindMethod: SEL [] #[:bind _ :atIndex _])
                   (defn render: int [encoder: id]
                     #[encoder :bind #[encoder :source] :atIndex 2]
                     #[encoder :bind @\"name; #[]\" :atIndex 3]
                     #[encoder :count 1]
                     #[encoder :count])" :m)
          code (compiler/emit :m forms {})]
      (assert (str/includes? code "@selector(count)"))
      (assert (str/includes? code "@selector(count:)"))
      (assert (str/includes? code "@selector(bind:atIndex:)"))
      (assert (str/includes? code "[encoder count:1]"))
      (assert (str/includes? code "[encoder count]"))
      (assert (str/includes? code "[encoder bind:[encoder source] atIndex:2]"))
      (assert (str/includes? code "[encoder bind:@\"name; #[]\" atIndex:3]"))
      (spit client (str "@interface Encoder
- (id)source;
- (void)bind:(id)source atIndex:(int)index;
- (void)count:(int)n;
- (int)count;
@end\n" code))
      (doseq [lang ["objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-fsyntax-only" "-Wall" "-Werror" (str client))))
    (let [forms (read-forms "(defn f: int [] (compare \"plain\" @\"object\"))" :m)]
      (assert (str/includes? (compiler/emit :m forms {}) "compare(\"plain\", @\"object\")")))
    (let [source "(ns demo.m {:outputs [:m]})
                  ##(define SILENT)
                  (defn :static show: void [obj: id]
                    (objc/autoreleasepool
                      (display (objc/bridge obj : (* void)))
                      #[Logger :write @\"pair\" & 3 4]))
                  (defn main: int [argc: int, argv: (** char)]
                    (show (lookup (get argv 0)))
                    0)"
          code (:code (first (compiler/compile-module (compiler/read-module source)
                                                     "demo.m.clo" {:standalone true})))]
      (doseq [part ["#define SILENT\n" "static void show" "@autoreleasepool {"
                    "((__bridge void *)obj)" "[Logger write:@\"pair\", 3, 4]"
                    "\nint main(int argc, char **argv)"]]
        (assert (str/includes? code part) code))
      (spit client (str "@interface Logger\n+ (void)write:(id)format, ...;\n@end\n"
                        "void display(void *); id lookup(const char *);\n" code))
      (doseq [lang ["objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-fobjc-arc" "-fsyntax-only" "-Wall" "-Werror" (str client))))
    (let [source "(ns startup.c {:outputs [:c]})
                  (def :static ready: int)
                  @(__attribute__ constructor)
                  (defn :static start: void [] (set! ready 1))
                  (defn main: int [] (- 1 ready))"
          module (compiler/read-module source)]
      (spit client (:code (first (compiler/compile-module module "startup.c.clo" {:standalone true}))))
      (doseq [lang ["c" "c++"]]
        (run {} "clang" "-x" lang "-Wall" "-Werror" (str client) "-o" exe)
        (run {} exe)))
    ;; A second translation unit must see the exported thread-local definition.
    (let [source "(ns sample.h {:outputs [:h]})
                  (def :_Thread_local channel: int)
                  (def :static ratio: (const float) 1.25f)
                  (defstruct (typedef Pair) [a: int, b: int])
                  (_Static_assert (= (offsetof Pair b) (sizeof int)) \"pair layout\")
                  (defn sample: float [] ratio)"
          module (compiler/read-module source)
          code (:code (first (compiler/compile-module module "sample.h.clo" {:standalone true})))
          writer (fs/file dir "writer.c")]
      (assert (str/includes? code "static const float ratio"))
      (spit writer (str "#include <stddef.h>\n" code "\nvoid update(void) { channel = (int)(sample()*4); }\n"))
      (spit client "extern _Thread_local int channel;
                    void update(void);
                    int main(void) { update(); return channel != 5; }")
      (run {} "clang" "-std=c11" "-Wall" "-Werror" (str writer) (str client) "-o" exe)
      (run {} exe))
    (let [source "##(include \"cstring\")
                  (def :static :constexpr label: (* (const char)) \"VHF\")
                  (def :static :constexpr bytes: int (* 12 4))
                  (static_assert (= (sizeof float) 4))
                  (static_assert (= bytes 48))
                  (defn main: int [] (strcmp label \"VHF\"))"
          code (compiler/emit :c (read-forms source) {})]
      (spit client code)
      (run {} "clang++" "-x" "c++" "-std=c++17" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe)
      (spit client (str/replace code "== 48" "== 49"))
      (let [{:keys [exit err]} (p/shell {:continue true :err :string :shutdown p/destroy}
                                         "clang++" "-x" "c++" "-std=c++17" "-fsyntax-only" (str client))]
        (assert (and (pos? exit) (str/includes? err "static assertion failed")) err)))
    ;; math.h owns the signatures of direct native calls.
    (doseq [bad ["(fabsf 1f 2f)" "(fminf 1f)" "(atan2 1f)" "(call handlers 0 1 2)"]]
      (let [forms (read-forms (str "(defn f: float [] " bad ")"))
            code (compiler/emit :c forms {})]
        (spit client (str "#include <math.h>\n#include \"native.h\"\n" code))
        (let [{:keys [exit err]} (p/shell {:continue true :err :string :shutdown p/destroy}
                                         "clang" "-fsyntax-only" (str client))]
          (assert (and (pos? exit) (str/includes? err "arguments")) err))))
    ;; The host also resolves math names and overloads in shared modules.
    (doseq [target [:c :glsl]
            [expr output] [["(sinh (sin x))" "sinh(sin(x))"]
                           ["(atan2 x)" "atan2(x)"]
                           ["(atan x x)" "atan(x, x)"]
                           ["(min x (max x x))" "min(x, max(x, x))"]]]
      (let [forms (read-forms (str "(defn f: float [x: float] " expr ")"))
            code (compiler/emit target forms {})]
        (assert (str/includes? code (str "return " output ";")) code)))
    (let [module (compiler/read-module
                   "(ns calls {:outputs [:h :glsl]}) (defn f: double [] (unknown))")]
      (doseq [{:keys [code]} (compiler/compile-module module "calls.clo" {:standalone true})]
        (assert (str/includes? code "return unknown();") code)))))

;;——————————————————————————————————————————————————————————————————————————————
;; Host integration
;;——————————————————————————————————————————————————————————————————————————————

(defn host-tests [dir]
  (let [emit #(-> (compiler/read-module (str "(ns host.h {:outputs [:h] " %1 "})\n" %2))
                  (compiler/compile-module "host.h.clo" {:standalone true}) first :code)
        code (emit ""
                   "(defn :static :inline make-pair: Pair [x: int] (init : Pair x 2))
                    (defn read-x: int [p: (* (const Pair))] p->x)
                    (defn read-y: int [p: (> Pair struct *)] p->y)
                    (defn store: void [p: Pair*]
                      (when (not p) (return))
                      (set! *p (make-pair 3))
                      (set! saved *p))
                    (defn test: int []
                      (var bytes: [Byte 4])
                      (var log: [char 4])
                      (memcpy bytes \"a\\n\\t\" 4)
                      (memcpy log bytes 4)
                      (when (not= (get log 1) 10) (return 0))
                      (when (not= (get log 2) 9) (return 0))
                      (var pair: Pair (make-pair 1))
                      (store &pair)
                      (+ (read-x &pair) (read-y &saved)))")
        source (fs/file dir "host.c")
        exe (str (fs/path dir "host"))]
    (let [code (emit "" "(def :static enabled: bool true) (defn disable: void [] (set! enabled false))")]
      (assert (str/includes? code "static bool enabled = true;"))
      (assert (str/includes? code "enabled = false;")))
    (let [forms (read-forms "(defn enabled: bool [x: bool] x)")]
      (assert (str/includes? (compiler/emit :c forms {}) "bool enabled(bool x)"))
      (assert (str/includes? (compiler/emit :c forms {}) "bool enabled(bool x)"))
      (assert (str/includes? (compiler/emit :glsl forms {}) "bool enabled(bool x)")))
    ;; A numeric literal selects the int overload even when Clothe tracks it as bool.
    (let [calls (emit "" "(defn check-literals: int []
                            (+ (pick true) (pick false) (pick 1) (pick 0)))")]
      (spit source (str "int pick(bool x) { return x ? 1 : 2; }
                         int pick(int x) { return x ? 4 : 8; }\n" calls
                        "int main() { return check_literals() != 15; }"))
      (doseq [lang ["c++" "objective-c++"]]
        (run {} "clang" "-x" lang "-std=c++17" "-Wall" "-Werror" source "-o" exe)
        (run {} exe)))
    ;; Match a separately compiled host's Boolean layout and callback ABI.
    (doseq [[lang std] [["c" "gnu89"] ["c" "c99"] ["c++" "c++17"]
                        ["objective-c" "c11"] ["objective-c++" "c++17"]]]
      (let [host (fs/file dir "flag-host.c")
            decls (emit "" "(defstruct Packet [active: bool, next: char, bits: [bool 2]])
                            (typedef Callback: (* (fn: bool [bool])))
                            (declare :extern flip: bool [x: bool])
                            (defn update: void [p: bool*, cb: Callback]
                              (set! *p (cb *p)))")]
        (spit host "#include <stdbool.h>\nbool flip(bool x) { return !x; }")
        (spit source (str "#include <stdbool.h>\n#include <stddef.h>\n" decls
                          "struct Native { bool active; char next; bool bits[2]; };
                           int main(void) {
                             struct Packet p = {false, 31, {false, true}};
                             bool (*cb)(bool) = flip;
                             update(&p.active, cb);
                             return !p.active || p.next != 31 || !p.bits[1]
                                 || sizeof(p) != sizeof(struct Native)
                                 || offsetof(struct Packet, next) != offsetof(struct Native, next);
                           }"))
        (run {} "clang" "-x" lang (str "-std=" std) "-Wall" "-Werror" source host "-o" exe)
        (run {} exe)))
    (let [math (emit "" "(defn magnitude: int [x: int] (abs x))
                         (defn positive: float [x: float] (abs x))
                         (defn wave: float [x: float] (sin x))
                         (defn bounded: int [] (max 0 (min (sample) 3)))")
          cpp (fs/file dir "math.cpp")]
      (spit cpp (str "#include <algorithm>\n#include <cmath>\n#include <cstdlib>\n"
                     "using namespace std;
                      int calls;
                      int sample() { ++calls; return 4; }\n" math
                     "int main() {
                        float x = -0.25f;
                        return magnitude(-2) != abs(-2) || positive(x) != abs(x)
                            || wave(x) != sin(x) || bounded() != 3 || calls != 1;
                      }"))
      (assert (str/includes? math "return abs(x);"))
      (run {} "c++" "-std=c++17" cpp "-o" exe)
      (run {} exe))
    (let [flags (emit "" "(defn matches: int [x: Flags, p: int*]
                            (when p (set! *p (bit-and x 1)))
                            (while p (break))
                            (if (and p (bit-and x MASK)) (return 1) (return 0))
                            0)
                          (defn present: int [p: int*] (if p 1 0))
                          (defn count-if: int [p: int*]
                            (var i 0)
                            (while (and p (not i)) (set! i 1))
                            i)")]
      (spit source (str "typedef int Flags;\n#define MASK 1\n" flags
                        "int main(void) {
                           int x, i;
                           for (i = 0; i < 4; ++i)
                             if (matches(i, &x) != (i & MASK) || x != (i & 1)) return 1;
                           return matches(1, 0) || present(0) || !present(&x)
                               || count_if(0) || !count_if(&x);
                         }"))
      (run {} "cc" "-std=c99" source "-o" exe)
      (run {} exe))
    (let [storage (emit "" "(defn read-out: int []
                              (var x: int)
                              (var p: int*)
                              (var view: (> int const *))
                              (fill &x)
                              (set! p &x)
                              (set! view p)
                              *view)")]
      (spit source (str "static void fill(int *p) { *p = 7; }\n" storage
                        "int main(void) { int x; fill(&x); return read_out() != x; }"))
      (run {} "cc" "-std=c99" source "-o" exe)
      (run {} exe))
    (let [refs (emit "" "(defn sum: int [x: int&, y: (const int)] (+ x y))
                         (defn read-count: Count [x: (> Count const &)] x)
                         (defn check-sum: int [x: int&] (sum x 2))")
          cpp (fs/file dir "refs.cpp")]
      (spit cpp (str "using Count = int;\n" refs
                     "int reference(int &x, const int y) { return x + y; }\n"
                     "int main() { int x = 7; return check_sum(x) != reference(x, 2) || read_count(x) != x; }"))
      (run {} "c++" "-std=c++17" cpp "-o" exe)
      (run {} exe))
    (assert (str/includes? code "\nvoid store(Pair *p)"))
    (assert (str/includes? code "static inline Pair make_pair"))
    (assert (str/includes? code "read_x(const Pair *p)"))
    (assert (str/includes? code "read_y(struct Pair *p)"))
    ;; A tag and a typedef may share a spelling and denote different C types.
    (let [pointers (emit "" "(defn inspect: void [a: History**, b: (> History struct **),
                                                 c: (> History struct const *)]
                               (return))")]
      (assert (str/includes? pointers "inspect(History **a, struct History **b, const struct History *c)"))
      (spit source (str "typedef int History; struct History { int x; };\n" pointers
                        "int main(void) { History *a = 0; struct History *b = 0; inspect(&a, &b, b); }"))
      (run {} "clang" "-std=c99" "-Wall" "-Werror" "-fsyntax-only" (str source)))
    (doseq [bad [":exports [missing]" ":exports [f f]" ":exports f"]]
      (assert (try (emit bad "(defn f: int [] 1)") false
                   (catch clojure.lang.ExceptionInfo _ true)) bad))
    (doseq [bad ["(ns f.c {:outputs [:c]}) (defn ^:dllimport f: int [] 0)"
                 "(ns f.h {:outputs [:h]}) (declare ^:dllimport x: int)"
                 "(ns f.c {:outputs [:c]}) (defn ^:extern-c f: int [] 0)"
                 "(ns f.h {:outputs [:h]}) (defn f: int [^:extern-c x: int] x)"
                 "(ns f.h {:outputs [:h]}) (defn ^:constructor f: void [] (start))"
                 "(ns f.c {:outputs [:c]}) (defn ^:constructor f: int [] 0)"
                 "(ns f.c {:outputs [:c]}) (defn ^:constructor f: void [x: int] (run x))"
                 "(ns f.c {:outputs [:c]}) (def :static ^:constructor x: int)"
                 "(ns f.h {:outputs [:h]}) (defn f: int [^:export x: int] x)"
                 "(ns f.h {:outputs [:h]}) (defn ^:private f: int [] 1)"
                 "(ns f.h {:outputs [:h]}) (declare :extern ^:export f: int [])"
                 "(ns f.c {:outputs [:c]}) (defn ^:export f: int [] 1)"
                 "(ns f {:outputs [:h :glsl]}) (defn ^:export f: double [] 1.0)"]]
      (assert (try (compiler/read-module bad) false
                   (catch clojure.lang.ExceptionInfo _ true)) bad))
    ;; A pointer to const data can be rebound without allowing stores through it.
    (spit source (str (emit "" "(def :static saved: (* (const float)))
                                (def :static item: (> Thing struct const *))
                                (defn remember: void [p: (> Thing struct const *)] (set! item p))
                                (defn bind: void [p: (* (const float))] (set! saved p))")
                      "int main(void) { float a = 1, b = 2; remember(0); bind(&a); bind(&b); return item || *saved != 2; }"))
    (run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe)
    (run {} exe)
    ;; Shared storage can have a single owner even when the owner exports no functions.
    (let [forms "(def shared-count: int) (defn count-up: void [] (set! shared-count (+ shared-count 1)))"
          owner (fs/file dir "owner.c")]
      (spit owner (str (emit "" forms) "void step(void) { count_up(); }"))
      (spit source (str (emit "" "(declare :extern shared-count: int) (declare :extern step: void [])")
                        "int main(void) { step(); return shared_count != 1; }"))
      (run {} "clang" "-std=c99" "-fno-common" (str owner) (str source) "-o" exe)
      (run {} exe))
    (let [flags "(defn choose: unsigned [n: unsigned]
                   (var result: unsigned n)
                   ##(if (and ENABLE (not SKIP))
                       (set! result (+ n 1))
                       (set! result (- n (unsigned 1))))
                   ##(when (or EXTRA MORE) (set! result (* 2 n)))
                   (var copy: Count)
                   (set! copy (cast result : Count))
                   (cast copy : unsigned))
                 (defn negate: Pair [v: Pair] (- v))
                 (defn phase: unsigned [n: unsigned]
                   (+ (quot n (unsigned 60)) (rem n 60)))"]
      (spit source (str "typedef unsigned Count; typedef float Pair __attribute__((ext_vector_type(2)));\n" (emit "" flags)
                        "int main(void) { return negate((Pair){1,2})[1] != -2 || choose(5) != EXPECT || phase(90) != 31; }"))
      (doseq [[expect defs] [[4 []] [4 ["-DENABLE=0"]] [6 ["-DENABLE"]] [4 ["-DENABLE" "-DSKIP"]] [10 ["-DMORE"]]]]
        (apply run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe (str "-DEXPECT=" expect) defs)
        (run {} exe)))
    ;; Alternatives can share an exported name. Both bodies must check.
    (let [choice "##(if (defined MODE)
                       (defn select-mode: int [] 1)
                       (defn select-mode: int [] 0))"]
      (spit source (str (emit "" choice) "\nint main(void) { return select_mode() != EXPECT; }"))
      (doseq [[expect defs] [[0 []] [1 ["-DMODE=0"]] [1 ["-DMODE=1"]]]]
        (apply run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe (str "-DEXPECT=" expect) defs)
        (run {} exe))
      (assert (try (compiler/emit :glsl (read-forms choice) {}) false
                   (catch clojure.lang.ExceptionInfo _ true))))
    (let [pointer "(defn identity-ptr: (* (const char)) [p: (* (const char))] p)"]
      (spit source (str (emit "" (str "(declare :extern label: (* (const char)) []) " pointer))
                        "const char *label(void) { return \"ok\"; }\n"
                        "int main(void) { return identity_ptr(label())[0] != 'o'; }"))
      (run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe)
      (run {} exe))
    (let [table (fn [spec]
                  (emit "" (str "(defn cell: int []
                                   (var :static grid: " spec " [[1 2] [3 4] [5 6]])
                                   (get-in grid [2 1]))")))
          flat (table "[(const int) 3 2]")]
      (assert (= flat (table "[[(const int) 2] 3]")))
      (assert (str/includes? flat "static const int grid[3][2]"))
      (let [global (emit "" "(def :static grid: [(const int) 3 2] [[1 2] [3 4] [5 6]])
                             (defn cell: int [] (get-in grid [2 1]))")]
        (assert (str/includes? global "static const int grid[3][2] = {{1, 2}, {3, 4}, {5, 6}};"))
        (spit source (str global "int main(void) { return cell() != 6; }"))
        (run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe)
        (run {} exe))
      (assert (= (emit "" "(defn f: void [x: [float 2 3 4]] (return))")
                 (emit "" "(defn f: void [x: [[float 3 4] 2]] (return))")))
      (assert (str/includes? (emit "" "(defn f: void [x: (array int 2)] (return))")
                             "array<int, 2> x")))
    (let [aliases "(typedef EndFrame: (* (fn: void [])))
                   (typedef FrameRow: [float 3])"
          code (emit "" aliases)]
      (assert (str/includes? code "typedef void (*EndFrame)(void);"))
      (assert (str/includes? code "typedef float FrameRow[3];"))
      (spit source (str code "
static FrameRow row;
static void finish(void) { row[2] = 1; }
int main(void) {
    EndFrame end = finish;
    EndFrame *slot = &end;
    (*slot)();
    return row[2] != 1;
}"))
      (doseq [[lang std] [["c" "c99"] ["c++" "c++17"]]]
        (run {} "clang" "-x" lang (str "-std=" std) "-Wall" "-Werror" (str source) "-o" exe)
        (run {} exe)))
    (let [callbacks (emit "" "(defstruct Hooks
                                [start: (* (fn: void [])),
                                 pick: (* (fn: (* int) [int int]))])
                              (defn dispatch: int [hooks: (> Hooks struct *), apply: (* (fn: int [int]))]
                                (var :static start: (* (fn: void [])))
                                (var transform: (* (fn: int [int])) apply)
                                (set! start hooks->start)
                                (start)
                                (transform #*(hooks->pick 2 3)))")]
      (assert (str/includes? callbacks "void (*start)(void)"))
      (spit source (str callbacks "
static int x;
static void begin(void) { x = 1; }
static int *pick(int a, int b) { x += a * b; return &x; }
static int twice(int i) { return 2 * i; }
int main(void) {
    struct Hooks hooks = {begin, pick};
    return dispatch(&hooks, twice) != 14;
}"))
      (doseq [[lang std] [["c" "c99"] ["c++" "c++17"]]]
        (run {} "clang" "-x" lang (str "-std=" std) "-Wall" "-Werror" (str source) "-o" exe)
        (run {} exe)))
    (let [pointers (emit "" "(defn bump: int [x: int**]
                                (set! **x (+ **x 1))
                                **x)")]
      (spit source (str pointers "
int main(void) {
    int value = 1, *p = &value;
    return bump(&p) != 2 || value != 2;
}"))
      (doseq [[lang std] [["c" "c99"] ["c++" "c++17"]]]
        (run {} "clang" "-x" lang (str "-std=" std) "-Wall" "-Werror" (str source) "-o" exe)
        (run {} exe)))
    (let [nested (emit "" "(defn rows: (* (* (const char))) [p: (* (* (* (const char))))]
                              *p)
                            (defn initial: int [names: [(* (* (const char))) 2]]
                              (get-in names [1 0 0]))")]
      (assert (= nested (emit "" "(defn rows: (** (const char)) [p: (*** (const char))]
                                    *p)
                                  (defn initial: int [names: [(** (const char)) 2]]
                                    (get-in names [1 0 0]))")))
      (assert (str/includes? nested "const char **rows(const char ***p)"))
      (assert (str/includes? nested "const char **names[2]"))
      (spit source (str nested "
int main(void) {
    const char *name = \"Ada\";
    const char **table = &name;
    const char **names[2] = {0, rows(&table)};
    return initial(names) != 'A';
}"))
      (doseq [[lang std] [["c" "c99"] ["c++" "c++17"]]]
        (run {} "clang" "-x" lang (str "-std=" std) "-Wall" "-Werror" (str source) "-o" exe)
        (run {} exe)))
    (assert (str/includes? code "read_x(const Pair *p)"))
    (assert (str/includes? code "read_y(struct Pair *p)"))
    (spit source (str "#include <string.h>\ntypedef unsigned char Byte;\ntypedef struct Pair { int x, y; } Pair; static Pair saved;\n" code
                      "int main(void) { store(0); return test() != 5; }"))
    (run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe)
    (run {} exe)
    (doseq [bad ["##(if MODE (defn f: int [] 0) (defn f: int [] (return)))"
                 "##(if (defined A B) (declare :extern f: int []) (declare :extern g: int []))"
                 "##(if MODE (do) (declare :extern f: int []))"
                 "##(if MODE (declare :extern f: int []))"
                 "(defn f: void [] (cast 1 : float))"
                 "(defn f: void [] (cast void))"
                 "(defn f: void [] (return 1))"
                 "(defn f: void [] (set! (deref) 1))"
                 "(defn f: int [] (var last-ms 0) (set! last_ms 1) last-ms)"
                 "(defn f: int [] ##(if MODE 1 2))"
                 "(defn f: void [] ##(when (fetch) (return)))"
                 "(defn f: void [] ##(when MODE))"
                 "(defn f: void [] ##(if MODE (return)))"
                 "(defn f: void [] ##(if MODE (return) (return 1)))"
                 "(defn f: void [] (run (objc/block : void [])))"
                 "(defn f: void [] (run (objc/block : int [x: int, x: int] x)))"
                 "(defn f: void [] (while true (run (fn: void [] (break)))))"
                 "(defn f: void [] (while true (run (objc/block : void [] (break)))))"
                 "(def :static :thread_local x: (objc/unsafe-unretained int)) (defn f: void [] (run))"
                 "(defn f: void [] (var x: (objc/weak int) 1))"
                 "(defn f: void [] (var x: (objc/weak id id) obj))"
                 "(typedef Bad)"
                 "(typedef Bad: (* (fn void [])))"
                 "(typedef Bad: (* (fn: void [void])))"
                 "(typedef Bad: int float)"
                 "(defn f: int [a: [[int] 3]] 0)"
                 "(defn f: int [a: [[int 0] 3]] 0)"
                 "(defn f: void [x: void&] (return))"
                 "(defn f: void [x: (const void)] (return))"
                 "(defn f: void [] (var a: [[int 2] 1] [[1]]))"
                 "(defn f: int [cb: (* (fn: int [void]))] 0)"
                 "(defn f: int [cb: (* (fn: int int))] 0)"
                 "(defn f: int [cb: (* (fn: int [] extra))] 0)"
                 "(defn f: int [cb: (fn: int [])] 0)"
                 "(defn f: (* [int 3]) [] 0)"
                 "(defn f: Pair [] (init Pair x y))"
                 "(defn f: Pair [] (init : Pair))"]]
      (assert (try (emit "" bad) false (catch clojure.lang.ExceptionInfo _ true)) bad))))

;;——————————————————————————————————————————————————————————————————————————————
;; Reader and literals
;;——————————————————————————————————————————————————————————————————————————————

(defn comment-tests []
  (let [swift (compiler/load-language "swift")]
    (doseq [[kind dialect] (assoc compiler/dialects :swift swift)]
      (let [form (case kind
                   (:java :cs) "(defclass Foo (Run: void []\n ;; inside\n (work)))"
                   :swift "(defn f: Int []\n ;; inside\n 1)"
                   (:plist :mobileconfig) (plist-source "[1\n ;; inside\n 2]")
                   :html "[body\n ;; inside\n [br]]"
                   :css "[body\n ;; inside\n {:margin 0}]"
                   (:js :lua :py) "(defn f []\n ;; inside\n 1)"
                   "(defn f: int []\n ;; inside\n 1)")
            code (compiler/compile-source dialect (str ";; head\r\n" form " ; tail\n;; end"))]
        (assert (= (compiler/compile-source dialect (str/replace form " ;; inside\n" "")) code) code))))
  (let [module (compiler/read-module
                 ";; file
                  (ns sample {:outputs [:js :py]})
                  (def a 1)
                  ;; shared
                  #?(:js ;; script
                     (def b 2) :py ;; python
                     (def b 3))
                  #?@(:js [;; selected
                           (log \"; string\")]
                      :py [;; other
                           (print a)])")
        outputs (mapv :code (compiler/compile-module module "sample.clo" {}))]
    (assert (= ["let a = 1;\nlet b = 2;\nlog(\"; string\");\n"
                "a = 1\nb = 3\nprint(a)\n"] outputs) outputs))
  (let [js #(compiler/compile-source (compiler/dialect :js) %)]
    (assert (= (js "(defn f [] (const {x ...rest} obj) {:x x :y [nil true]})")
               (js "(defn f [] (const {x ;; field\n ...rest} obj) {:x x ;; value\n :y [nil ;; item\n true]})"))))
  (let [dialect (compiler/dialect :glsl)
        code (compiler/compile-source dialect ";; shader\n\n##(version 300 es)\n(def uv: vec2)")]
    (assert (str/starts-with? ((:standalone dialect) code {}) "#version 300 es\n// Generated by Clothe\n"))))

(defn native-attribute-tests []
  (doseq [kind [:c :cpp :m :mm :h]]
    (let [emit #(compiler/compile-source (compiler/dialect kind) %)
          source "@(__attribute__ used) @(__attribute__ noinline) (defn :static f: int [] 1)"
          forms (read-forms (str source " (defn g: int [] 2)") kind)]
      (assert (= 2 (count forms)))
      (assert (str/includes? (emit source) "__attribute__((used)) __attribute__((noinline)) static int f("))
      (assert (= (emit "(defn g: int [] 2)") (compiler/emit kind forms {:only #{'g}})))
      (assert (= (emit source) (compiler/emit kind forms {:only #{'f}})))
      (assert (str/includes? (emit (str "#?@(" kind " [@(__declspec dllimport) (declare f: int [])]"
                                        " :java [@Deprecated (defclass T)])"))
                             "__declspec(dllimport) int f("))
      (assert (str/includes? (emit "@(__attribute__ used) (def :static x: int 1)")
                             "__attribute__((used)) static int x = 1;"))
      (assert (str/includes? (emit "@(__attribute__ (aligned 16)) (typedef A: int)")
                             "__attribute__((aligned(16))) typedef int A;"))
      (assert (str/includes? (emit "(defn f: void [] @(__attribute__ unused) (var x: int 1))")
                             "__attribute__((unused)) int x = 1;"))
      (doseq [bad ["@(__attribute__ used)" "@(__attribute__) (def x: int)"
                   "@(__declspec) (declare f: int [])" "@(other x) (def x: int)"
                   "@(__attribute__ used) (run)" "(defn f: void [] (__declspec dllimport))"
                   "(defn f: void [] (__attribute__ used))"]]
        (assert (fails? #(emit bad)) [kind bad]))))
  (doseq [kind [:metal :glsl]]
    (assert (fails? #(read-forms "@(__attribute__ used) (def x: float 0.0)" kind)))))

(defn reader-tests []
  (doseq [kind [:c :cpp :m :mm :h]]
    (let [emit #(compiler/compile-source (compiler/dialect kind) %)
          source "(defn f: int [] (__asm__ \"nop\n  nop\"))"
          code (emit source)]
      (assert (str/includes? code "__asm__(\"nop\\n  nop\");") kind)
      (assert (not (str/includes? code "return __asm__")) kind)
      (assert (= code (emit (str "#?(" kind " " (str/replace source "\n" "\\n") " :js (f))"))) kind)
      (assert (str/includes? (emit "(defn f: float [x: float] (__builtin_sqrtf x))")
                             "return __builtin_sqrtf(x);") kind)))
  (doseq [kind [:c :cpp :m :mm :h]]
    (let [emit #(compiler/compile-source (compiler/dialect kind) %)
          source "(defn f: void [n: int] (case n 1 ,2, 3 (return)))"]
      (assert (str/includes? (emit (str "#?(" kind " " source " :js (def xs [1, , 2]))"))
                             "case 1:\n    case 2:\n    case 3: {") kind)))
  (doseq [kind [:c :cpp :m :mm :h :metal :glsl :java :cs]]
    (assert (= '[x :clothe/type T] (read-forms "x: T" kind) (read-forms "x : T" kind)) kind)
    (assert (= '[a b c :clothe/type T] (read-forms "a b c: T" kind)) kind)
    (assert (= [1 2 4] (let [[x _ t] (read-forms "x: T" kind)]
                         [(:col (meta x)) (:end-col (meta x)) (:col (meta t))])) kind)
    (doseq [old [":-" ":=" ":->"]]
      (assert (fails? #(read-forms old kind)) [kind old])))
  (doseq [kind [:py :js :lua]]
    (doseq [text ["(f: x)" "(f : x)"]]
      (assert (fails? #(read-forms text kind)) kind)))
  (assert (= '[x :clothe/type T] (read-forms "#?@(:c [x: T] :py [(get a #[x:])])" :c)))
  (assert (= "a[x:]\n" (compiler/compile-source (compiler/dialect :py)
                                    "#?(:c (declare x: int) :py (get a #[x:]))")))
  (let [source "#?(:c (declare x: int,) :py (get xs #[:, (inc i), :]))"]
    (assert (= "int x;\n" (compiler/compile-source (compiler/dialect :c) source)))
    (assert (= "xs[:, (i + 1), :]\n" (compiler/compile-source (compiler/dialect :py) source))))
  (doseq [kind [:c :cpp :m :mm :h]]
    (assert (= '[(deref p) (addr row) **] (read-forms "*p &row **" kind)))
    (assert (= '[(deref (find-ptr x)) (addr (get xs i)) (deref (deref p))]
               (read-forms "#*(find-ptr x) #&(get xs i) **p" kind)))
    (assert (= '[(* (f) x) (& Frame) (** T) addr] (read-forms "(*(f) x) (& Frame) (** T) addr" kind)))
    (doseq [bad ["#**(x)" "#&" "#*p" "#* *p" "#&view.x" "(addr x)" "(deref p)"]]
      (assert (fails? #(read-forms bad kind)) [bad kind])))
  (doseq [bad ["#*args" "#**opts" "#* obj.items" "#* *args"]]
    (assert (fails? #(read-forms bad :py)) bad))
  (let [branches "#?(:c **p :py **opts)"]
    (assert (= '[(deref (deref p))] (read-forms branches :c)))
    (assert (= '[(py/kwargs opts)] (read-forms branches :py))))
  (let [branches "#?(:c #*(find-ptr x) :py #*(items) :cpp #&(get xs i) :m #[obj :draw])"]
    (assert (= '[(deref (find-ptr x))] (read-forms branches :c)))
    (assert (= '[(py/spread (items))] (read-forms branches :py)))
    (assert (= '[(addr (get xs i))] (read-forms branches :cpp))))
  (assert (= '[(py/kwargs (opts))] (read-forms "#?(:py #**(opts) :c &x)" :py)))
  (doseq [kind [:glsl :metal :swift :js :lua :java :cs]]
    (assert (fails? #(read-forms "#*(items)" kind))))
  (doseq [kind [:glsl :metal :swift]]
    (assert (= '[*p &row] (read-forms "*p &row" kind))))
  (let [swift (compiler/load-language "swift")]
    (doseq [token ["*p" "&row" "1f" "1.0L" ".5" "42UL" "0xFFu"]]
      (assert (fails? #(compiler/compile-source swift (str "(defn f: int [] " token ")"))) token)))
  (assert (= ["0xFF" "012" "-2" "1.25" "1e-3"]
             (mapv :text (read-forms "0xFF 012 -2 1.25 1e-3" :swift))))
  (assert (= [nil "u" "f" ""] (mapv :suffix (read-forms "0xFF 0xFFu -2F .5" :glsl))))
  (doseq [literal ["1ULL" "42uLL" "1L" "1e-2L"]]
    (assert (fails? #(read-forms literal :glsl)) literal))
  (doseq [kind [:c :cpp :m :mm :h :metal]]
    (let [numbers (read-forms "0xFF 0xFFu 42uLL -2F .5 1e-2L" kind)]
      (assert (= ["0xFF" "0xFFu" "42uLL" "-2.0F" ".5" "1e-2L"] (mapv :text numbers)))
      (assert (= [nil "u" "ull" "f" "" "l"] (mapv :suffix numbers)))))
  (assert (= '[(deref p)] (read-forms "#?(:swift value :c *p)" :c)))
  (assert (= "1.0" (:text (first (read-forms "#?(:swift 1.0 :c 1f)" :swift)))))
  (assert (fails? #(read-forms "#?(:swift 1f :c 1)" :c)))
  (let [source "#?(:c (get-width window) :m #[window :width])"]
    (assert (= '[(get-width window)] (read-forms source :c)))
    (assert (= '[(objc/send window :width)] (read-forms source :m))))
  (assert (= '[(objc/selector :width) (objc/send window :width)]
             (read-forms "#?@(:m [#[:width] #?(:m #[window :width] :c fallback)])" :m)))
  (doseq [[kind source] [[:c "^{:metal \"position\"} x"]
                         [:metal "#?(:c ^{:metal \"position\"} x :metal y)"]
                         [:c "#[window :width]"] [:cpp "#[:width]"] [:c "@\"name\""]
                         [:swift "##(include \"x.h\")"] [:glsl "L\"x\""]
                         [:metal "##(version 300 es)"] [:c "##(extension GL_EXT_example :enable)"]
                         [:glsl "##(import \"x.h\")"] [:glsl "(pp/version 300 es)"]
                         [:m "#?@(:c [#[window :width]] :m [ok])"]
                         [:m "#?(:m (f #?(:m ok :c #[x :width])))"]
                         [:c "#?(:m #[x :width]) #[y :width]"]]]
    (assert (fails? #(read-forms source kind)) source))
  (let [header "(ns demo {:outputs [:m :c]})\n"
        shared "(defn width: int [] #[window :width])"
        error (try (compiler/read-module (str header shared)) nil
                   (catch clojure.lang.ExceptionInfo e e))]
    (assert (= [2 (inc (str/index-of shared "#["))] ((juxt :row :col) (ex-data error))))
    (assert (str/includes? (ex-message error) ":c")))
  (let [source "(ns demo {:outputs [:m :c]})\n(defn width: int [] #?(:m #[w :width] :c (width-of w)))"
        {:keys [forms]} (compiler/read-module source)]
    (assert (= '(objc/send w :width) (last (first (:m forms)))))
    (assert (= '(width-of w) (last (first (:c forms))))))
  (let [[p address & more] (read-forms "  *p &view->eye.x (* x y) (* float) (& Frame)")]
    (assert (= '(deref p) p))
    (assert (= '(addr view->eye.x) address))
    (assert (= '((* x y) (* float) (& Frame)) more))
    (assert (= [3 4 5] [(:col (meta p)) (:col (meta (second p))) (:end-col (meta p))])))
  (assert (= '["*p &x" (set! (deref out) (addr frame))]
             (read-forms "\"*p &x\" ; *ignored\n(set! *out &frame)")))
  (let [[form] (read-forms
                 "; skip ##(when OFF ...) 2f\r\n  ##(when A\n      ##(if B (draw) (hide)))")]
    (assert (= '(pp/when A (pp/if B (draw) (hide))) form))
    (assert (= {:row 2 :col 3 :end-row 3 :end-col 30} (meta form)) (meta form))
    (assert (= 7 (:col (meta (last form))))))
  (let [literal (first (read-forms "  @\"a\\\"b\"" :m))]
    (assert (= "a\"b" (:text literal)))
    (assert (= 3 (:col (meta literal)))))
  (let [[message] (read-forms "; #[ignored label]\n  #[#[a :device] :bind (get xs i)]" :m)]
    (assert (= '(objc/send (objc/send a :device) :bind (get xs i)) message))
    (assert (= {:row 2 :col 3} (select-keys (meta message) [:row :col])))
    (assert (= 5 (:col (meta (second message))))))
  (let [[name arg data] (read-forms "^:constructor run, cam->view.x {:values [0x1f +1 -2 1e3 true false 012 -0x20]}")]
    (assert (and (= name 'run) (:constructor (meta name)) (= 1 (:col (meta name)))))
    (assert (= 'cam->view.x arg))
    (assert (= ["0x1f" "+1" "-2" "1e3" "true" "false" "012" "-0x20"]
               (mapv #(or (:text %) (str %)) (:values data)))))
  (assert (= ["a\n\";#(when X)\\\t" (symbol "std::move") '/]
             (read-forms "\"a\\n\\\";#(when X)\\\\\\t\" std::move /")))
  (assert (= ["-0.0f" "1.234567890123456789F" "1e-05f"]
             (mapv :text (read-forms "-0f,1.234567890123456789F 1e-05f"))))
  (doseq [[source col] [["@foo" 1] ["@\"open" 1] ["*1" 1] ["&nil" 1] ["&&View" 1]
                        ["(x" 1] ["#[x" 1] ["#[x)" 4] ["(objc/send x :length)" 2]
                        ["(objc/selector count)" 2] ["[x)" 3] ["{:x}" 1] ["{:a 1 :a 2}" 1]
                        ["\"open" 1] ["\"\\z\"" 1] ["##()" 1] ["##(foo 2)" 1]
                        ["#(include \"a.h\")" 1] ["#()" 1] ["#(foo 2)" 1]
                        ["#pp (when A (draw))" 1] ["#=(eval 1)" 1] ["^:export" 1]
                        ["0x10000000000000000ULL" 1] ["18446744073709551616ULL" 1]
                        ["09ULL" 1] ["1.0ULL" 1] ["0x" 1] ["09" 1] ["-1e" 1] ["1.0ff" 1] ["1e999" 1] ["1/2" 1]]]
    (assert (try (read-forms (str "; comment\r\n" source)) false
                 (catch clojure.lang.ExceptionInfo e
                   (= {:row 2 :col col} (select-keys (ex-data e) [:row :col])))) source)))

(defn float-tests []
  (let [forms (read-forms
                "(defn sample: float [x: float]\n  (fminf 1 (/ (fabsf x) 0.5f)))")
        code (compiler/emit :c forms {})]
    (assert (str/includes? code "return fminf(1, (fabsf(x) / 0.5f));"))
    (let [[s name x y z after] (read-forms
                                 "\" 0.25f \" gain-1f -0.0f 1f 1.25e-3F after ; 2f\n")]
      (assert (= [" 0.25f " 'gain-1f "-0.0f" "1.0f" "1.25e-3F"]
                 [s name (:text x) (:text y) (:text z)]))
      (assert (= 37 (:col (meta after))) (meta after)))
    (assert (try (read-forms "(defn f: float [] 0.5M)") false
                 (catch clojure.lang.ExceptionInfo _ true)))))

(defn literal-binding-tests []
  (doseq [[target result short explicit]
          [[:c "float" "(var x -0.0f) x" "(var x: float -0.0f) x"]
           [:c "bool" "(var x false) x" "(var x: bool false) x"]
           [:c "float" "(const x 1f) (const y: float x) y" "(const x: float 1f) (const y: float x) y"]
           [:c "double" "(const x 1e-5) x" "(const x: double 1e-5) x"]]]
    (let [emit #(compiler/emit target (read-forms (str "(defn f: " result " [] " % ")")) {})]
      (assert (= (emit explicit) (emit short)) short)))
  (doseq [[token type] [["0xFF" "int"] ["077u" "unsigned"] ["1L" "long"] ["2ul" "unsigned long"]
                        ["3ll" "long long"] ["4LLU" "unsigned long long"] ["1.25L" "long double"]
                        ["1e-5" "double"] [".5F" "float"]]]
    (let [code (compiler/emit :c (read-forms (str "(def x " token ")")) {})]
      (assert (str/includes? code (str type " x = " token ";")) code)))
  (let [forms (read-forms "(defn f: double [] (const x 0.5) x)")]
    (doseq [[target type] [[:c "double"] [:glsl "float"]]]
      (assert (str/includes? (compiler/emit target forms {}) (str type " x = 0.5;")))))
  (doseq [target [:glsl :metal]]
    (let [forms (read-forms "(defn f: float [] (var x 0.5) x)")]
      (assert (str/includes? (compiler/emit target forms {}) "float x = 0.5;"))))
  (let [code (compiler/emit :c (read-forms
                                "(defn f: void [count: size_t] (var x: auto (compute))
                                   (dotimes [i 8U j 4 k count] (use x i j k)))") {})]
    (doseq [fragment ["auto x = compute();" "unsigned i = 0; i < 8U" "int j = 0; j < 4" "int k = 0; k < count"]]
      (assert (str/includes? code fragment) code))))

;;——————————————————————————————————————————————————————————————————————————————
;; Dependencies and directives
;;——————————————————————————————————————————————————————————————————————————————

(defn dependency-tests []
  (assert (= "#define ENTRY fn_12\n#define OFFSET 0x00a0u\n#define ENABLED 1\n#define OPTION \"NAME\"\n"
             (compiler/emit :c (read-forms
                                 "##(define ENTRY fn-12) ##(define OFFSET 0x00a0u)
                                  ##(define ENABLED 1) ##(define OPTION \"NAME\")") {})))
  (let [emit #(compiler/compile-module
                (compiler/read-module
                  (str "(ns test.h {:outputs [:h]} " % ")\n"
                       "(defn f: void [] (set! out (+ counter unlisted)))"))
                "test.h.clo" {:standalone true})]
    (assert (= (emit "") (emit "(:globals [\"a.h\" :reads [counter]])")
               (emit "(:globals [\"b.c\" :writes [out]])")
               (emit "(:globals [\"a.h\" :reads [counter unused] :writes [counter]]
                                [\"b.c\" :writes [out]])")))
    (let [compile-header #(compiler/compile-module
                            (compiler/read-module
                              (str "#clothe {:langs [:h] :globals " % "}\n"
                                   "(defn f: void [] (set! out (+ counter unlisted)))"))
                            "test.h.clo" {:standalone true})]
      (assert (= (emit "") (compile-header "[[\"a.h\" :reads [counter]] [\"b.c\" :writes [out]]]")))
      (doseq [bad ["nil" "[]" "{}" "[[\"a.h\" :reads [host/x]]]" "[[\"a.h\" :writes x]]"]]
        (assert (fails? #(compile-header bad)) bad)))
    (doseq [bad ["(:globals)" "(:globals [host :reads [x]])" "(:globals [\"\" :reads [x]])"
                 "(:globals [\"a.h\"])" "(:globals [\"a.h\" :reads x])"
                 "(:globals [\"a.h\" :writes [host/x]])" "(:globals [\"a.h\" :reads [x: int]])"
                 "(:globals [\"a.h\" :reads [x] :reads [y]])" "(:globals [\"a.h\" :uses [x]])"
                 "(:globals [\"a.h\" :reads [x]]) (:globals [\"b.h\" :writes [y]])"]]
      (assert (try (emit bad) false (catch clojure.lang.ExceptionInfo _ true)) bad)))
  (let [emit #(compiler/emit :c (read-forms
                                 (str "##(include \"host.h\"" % ")\n"
                                      "(defn f: int [] (unlisted (lookup)))"))
                             {:include-paths {"host.h" "../host.h"}})
        bare (emit "")]
    (assert (str/includes? bare "#include \"../host.h\""))
    (assert (= bare (emit " :refer [lookup unused]"))))
  (doseq [form ["##(include :system \"old.h\")" "##(include :<>)" "##(include :<> \"../other.h\")"
                "##(include :<> \"bad.h\" :unknown [])" "##(include :other \"host.h\")"
                "##(define FOO 1 2)" "##(define FOO (+ 1 2))" "#[include \"host.h\"]" "##(include \"host.h\" :refer [1])"]]
    (assert (try (compiler/emit :c (read-forms (str "\n  " form " (defn f: int [] 0)")) {}) false
                 (catch clojure.lang.ExceptionInfo e
                   (= {:row 2 :col 3} (select-keys (merge (meta (:form (ex-data e))) (ex-data e)) [:row :col])))) form))
  (doseq [bad ["(pp/when X (f))" "(include \"host.h\")"]]
    (assert (try (compiler/emit :c (read-forms (str bad " (defn f: int [] 0)")) {}) false
                 (catch clojure.lang.ExceptionInfo _ true)) bad)))

;;——————————————————————————————————————————————————————————————————————————————
;; Invalid programs
;;——————————————————————————————————————————————————————————————————————————————

(defn negative-tests []
  (doseq [[target body] [[:c "(var x (sin 1.0)) x"]
                         [:c "(var x (+ 1.0 2.0)) x"]
                         [:c "(const x 1.0) (const y x) y"]
                         [:glsl "(const x (sin 1.0)) x"]]]
    (let [forms (read-forms (str "(defn f: double [] " body ")"))]
      (assert (try (compiler/emit target forms {}) false
                   (catch clojure.lang.ExceptionInfo e
                     (str/includes? (ex-message e) "Expected name: type value"))) body)))
  (doseq [bad ["##(import :<>)"
               "##(import \"a.h\" :refer [1])"
               "(pp/import \"a.h\")"
               "(defn f: int [] (import 1))"
               "(defn f: int [x: (> float)] 0)"
               "(defn f: int [x: (> float unknown *)] 0)"
               "(defn f: int [x: (> float [])] 0)"
               "(defn f: int [x: *float] 0)"
               "(defn f: int [x: &View] 0)"
               "(defn f: int [x: View&&] 0)"
               "(defn f: int [x: (* float*)] 0)"
               "(defn f: int [x: **int] 0)"
               "(defn f: int [x: (const View&)] 0)"
               "(defstruct Test [x: [float* 2]])"
               "(defn f: int [x: (> float View*)] 0)"
               "(using BadSlot: (* (objc/strong int)))"
               "(using BadSlot: (* (objc/strong id id)))"
               "##(when TEST (defn f: int [] 0))"
               "(using Wrong: 123)"
               "(_Static_assert true)"
               "(using Old int)"
               "(cpp/namespace 42 (def :inline scale 1.0))"
               "(cpp/namespace empty)"
               "(typedef Old int)"
               "(using Bad: int extra)"
               "(defn f: void [] (cpp/new))"
               "(defn f: void [x: (std::array float :size)] (return))"
               "(defn ^int f [^int x] x)"
               "(defn f: int [] (call handlers))"
               "(defn f: int [] (call handlers [0]))"
               "(defn f: int [] (call-in handlers []))"
               "(defn f: int [] (call-in handlers 0))"
               "(defn f: int [] ((get handlers 0) 1))"
               "(defn call-in: int [] 0)"
               "(defn ^void f [^{:tag ints :length 4} out] (set! out 0 1))"
               "(defn f: int [] (var ^int x 1) x)"
               "##(include \"extra.h\" [other 2]) (defn f: int [] 0)"
               "##(include \"extra.h\" :only [x]) (defn f: int [] 0)"
               "##(include \"extra.h\" :refer x) (defn f: int [] 0)"
               "##(include \"extra.h\" :refer [x: int]) (defn f: int [] 0)"
               "##(include \"extra.h\" :refer [host/x]) (defn f: int [] 0)"
               "##(include \"extra.h\" :refer [x] :refer [y]) (defn f: int [] 0)"
               "(defn f: int [p: (* (const camera extra))] 1)"
               "(defn f: void [p: (* (typedef Pair extra))] (return))"
               "(defn f: void [p: (* (typedef Pair))] (return))"
               "(defn f: void [p: (> Pair typedef *)] (return))"
               "(defn f: void [p: (typedef Pair)] (return))"
               "(defn f: int [a: [int 3]] (aget a 0))"
               "(defn f: void [a: [int 3]] (aset a 0 1))"
               "(defn f: int [a: [int 3]] (get a [0]))"
               "(defn f: int [a: [int 3]] (get a 0 1))"
               "(defn f: int [a: [int 3]] (get-in a []))"
               "(defn f: int [a: [int 3]] (get-in a 0))"
               "(defn f: void [a: [int 3]] (set-in! a [0]))"
               "(defn f: void [a: [int 3]] (set-in! a [] 1))"
               "(defn f: void [a: [int 3]] (set! a 0 1 2))"
               "(defn f: void [out: [int 0]] (set! out 0 1))"
               "(defn f: int [] (var a: [int 2] [1]) (get a 0))"
               "(defn f: int [] (var :static a: [int 2 2] [[1] [2 3 4]]) 1)"
               "(def :static a: [int 2 2] [[1] [2 3 4]])"
               "(defn f: int [] (var :static a: [int 2 0] [[] []]) 1)"
               "(defn f: int [a: (* [int])] 1)"
               "(defn f: void [] (dotimes [i: int, (count-rows)] (break)))"
               "(defn f: void [out: [int n]] (set! out 0 1))"
               "(defn f: int [] (var p: (struct a) (init : (struct a b) 1)) p.x)"
               "(defn f: int [x: Flags] (bit-or x 1 2))"
               "(defn f: int [] (bit-shift-left 2))"
               "(defn f: int [] (f 1))"
               "(defn f [x: float] x)"
               "(defn f [x: int, -> int] x)"
               "(defn f: int [x: int, -> int] x)"
               "(defn f: int 0)"
               "(declare :extern f [-> int]) (defn g: int [] 0)"
               "(defn f: void [] (dispatch (objc/block [-> void] (work))))"
               "(defn f: int [] (test (cpp/lambda [-> bool] true)))"
               "(defn f: int [] (var x (external)) x)"
               "(defn f: int [] host/bad-argument)"
               "(defn f: int [] (invalid..ns/name))"
               "(defn f: int [] (later)) (defn later: int [] 1)"
               "(defn f: int [] 1) (defn g: int [] (f 1))"
               "(defn f: int [] (min (return) 1))"
               "(defn f: float [x: (typedef A B)] x.a)"
               "(defn f: int [p: (> sample struct *)] (var y p->field) y)"
               "(defn f: int [p: (> sample struct *)] p->)"
               "(defn f: int [p: (> sample struct *)] p..value)"
               "##(include \"table.h\" [table: int, 2]) (defn f: int [] 0)"
               "(defn f: void [my-table: [(const int) 2]] (set! my_table 0 1))"
               "(defn f: void [out: [int]] (set! out 0 1))"
               "(defn f: void [] (case 1))"
               "(defn f: void [] (case 1 2 (return) 2 (return)))"
               "(defn f: void [] (case 1 2, 3 (return) 3 (return)))"
               "(defn f: void [] (case 1 2, 3))"
               "(defn f: void [] (case 1 2,, 3 (return)))"
               "(defn f: void [] (case 1 (+ 1 2) (return)))"
               "(def x 2147483648)"
               "(defn f: void [] (dotimes [i -1] (break)))"
               "(defn f: void [] (dotimes [i 1 j] (break)))"
               "(defn f: void [] (dotimes [i 1 j 0] (break)))"
               "(defn f: void [] (dotimes [a-b 1 a_b 2] (break)))"
               "(defn f: void [j: int] (dotimes [i 1 j 2] (break)))"
               "(defstruct point []) (defn f: int [] 0)"
               "(defstruct point [a-b: float, a_b: int]) (defn f: int [] 0)"
               "(defstruct point [x :]) (defn f: int [] 0)"
               "(defn f: int [] (var :static x: void) 0)"
               "(defn f: int [] (cast int 1))"
               "(defn f: int [] (cast 1 :as int))"
               "(defn f: int [] (cast 1 : int extra))"
               "(declare :extern f: void [a: int, a: int]) (defn g: int [] 0)"
               "(declare :extern f [x: int]) (defn g: int [] 0)"
               "(declare :extern a: int 2)"
               "(defn f: int {:fn-prefix \"bad\"} [] 1)"
               "(defn f: int {:typo API} [] 1)"
               "(defn f: int [] (var a: [int (+ 2 3)]) 0)"
               "(def :static :constexpr x: int) (defn f: int [] x)"
               "(static_assert) (defn f: int [] 1)"
               "(static_assert true false) (defn f: int [] 1)"
               "(enum A A) (defn f: int [] A)"
               "(enum [A 1] A)"
               "(enum [A])"
               "(defn f: void [] #[])"
               "(defn f: void [] #[enc])"
               "(defn f: void [] (objc/synchronized lock))"
               "(defn f: int [] (objc/synchronized lock (run)))"
               "(defn f: void [] (objc/autoreleasepool))"
               "(defn f: int [] (objc/autoreleasepool (run)))"
               "(defn f: int [] (objc/bridge id))"
               "(defn f: id [p: (* void)] (objc/bridge id p))"
               "(defn f: id [p: (* void)] (objc/bridge p :as id))"
               "(defn f: SEL [] #[:bind value])"
               "(defn f: SEL [] #[:bind _ :atIndex])"
               "(defn f: SEL [] #[:bind _ & value])"
               "(defn f: SEL [] #[:bad-name])"
               "(defn f: SEL [] #[:bind :atIndex])"
               "(defn f: void [] #[enc :count & 1])"
               "(defn f: void [] #[enc :bind 1 &])"
               "(defn f: void [] #[enc :bind 1 & 2 & 3])"
               "(defn f: void [] #[enc bind])"
               "(defn f: void [] #[enc bind 1])"
               "(defn f: void [] #[enc :bind 1 :atIndex])"
               "(defn f: void [] #[enc :bind 1 atIndex 2])"
               "(defn f: void [] #[enc :not-valid 1])"
               "(defn f: void [] #[enc :not-valid])"
               "(defn f: int [state: (& void)] 0)"
               "(defn f: void [] (doseq [x items] (visit x)))"
               "(defn f: int [state: (& Foo Bar)] 0)"
               "(enum [A 1 2])"
               "(defstruct (typedef int) [x: int])"
               "##(include \"../other.h\") (defn f: int [] 1)"]]
    (let [input (str "(ns test.h {:outputs [:h]}) ##(include \"table.h\") " bad)]
      (assert (try (compiler/compile-module (compiler/read-module input) "test.h.clo" {:standalone true})
                   false
                   (catch clojure.lang.ExceptionInfo _ true)) bad)))
  (doseq [body ["(if (< 1 2) (return 1)) 0"
                "(var i: void) 0" "(var i: (const int extra)) 0"
                "(const a: int 1) (const b: float) a"
                "(var ^int i: int 1) i" "(break) 0" "(continue) 0"
                "(var i: int 0) (var i: int 2) i"
                "(while 1) 0" "(if 1 2) 0"
                "(var i: int 0) (when (< i 1) (break)) i"]]
    (assert (try (compiler/emit :c (read-forms (str "(defn f: int [] " body ")")) {})
                 false
                 (catch clojure.lang.ExceptionInfo _ true)) body))
  (doseq [[target input] [[:glsl "(defn f: double [a: (* [double 2])] 1.0)"]
                          [:glsl "(defn f: double [v: vec2] (v.x))"]
                          [:glsl "(defn f: double [] (call-in handlers [0]))"]
                          [:glsl "(defn f: double [v: vec2] (.x v))"]
                          [:glsl "(defn f: double [v: vec2] (.y v))"]
                          [:glsl "(defn f: double [p: (typedef Rotation)] p.x)"]
                          [:glsl "(defn f: (struct point) [x: (struct point)] x)"]
                          [:m "(objc/deftype Box: Base [i: int] (:get : int [] i))"]
                          [:m "(objc/implementation Box (set: void [x: int, y: int] (return)))"]
                          [:c "(defn f: void [] (asm \"nop\"))"]
                          [:c "(defn f: void [] (__asm__))"]
                          [:c "(defn f: void [] (__asm__ x))"]
                          [:c "(defn f: void [] (__asm__ :volatile))"]
                          [:c "(defn f: void [] (__asm__ \"nop\" \"nop\"))"]
                          [:c "(defn f: void [] (__asm__ :volatile \"\" \"\"))"]
                          [:glsl "(def x: \"\")"]
                          [:glsl "(def x: \"in vec3; out vec4\")"]
                          [:glsl "(def x: \"uniform float[3]\")"]
                          [:glsl "(def x: float*)"]
                          [:c "(declare :static x: int nil)"]
                          [:c "(defn f: int [x-y: int] (var x_y 1) x_y)"]
                          [:glsl "(defn f: double [state: (* flex-endpoint)] state->progress)"]
                          [:c "(defn f: double [x: double] (const a-b: double x) (const a_b: double x) x)"]
                          [:c "(defn f: double [x: double] (set! x) x)"]]]
    (assert (try (compiler/emit target (read-forms input target) {})
                 false
                 (catch clojure.lang.ExceptionInfo _ true))
            (str "Accepted invalid source " input))))

;;——————————————————————————————————————————————————————————————————————————————
;; Projects and independent outputs
;;——————————————————————————————————————————————————————————————————————————————

(defn project-tests [dir]
  ;; The tool and the project can be installed in unrelated directories.
  (let [root (fs/create-dirs (fs/path dir "sample project"))
        src (fs/create-dirs (fs/path root "lib"))
        config (fs/file root "clothe.edn")
        invoke (fn [cwd & args]
                 (apply p/shell {:dir cwd :shutdown p/destroy :out :string :err :string :continue true}
                        "bb" "--config" (str (file "bb.edn")) "generate" args))]
    (spit config "{:demo {:roots [\"lib\"]
                         :modules {\"lib/count.h.clo\" {:guard \"DEMO_COUNT\" :previous-section \"lib/old.h.clo\"}}}}")
    (fs/create-dirs (fs/path src "_clothe"))
    (spit (fs/file src "_clothe/count.h") "// Generated by tools/clothe/generate.clj from lib/old.h.clo\n")
    (spit (fs/file src "count.h.clo") "(ns count.h {:outputs [:h]}) (defn count-items: int [] 3)")
    (spit (fs/file src "example.clo")
          "(ns example {:outputs [:h :glsl]})
           (defn between: #?(:h Point :glsl vec2) [x: double]
             (#?(:h lerp :glsl mix) (#?(:h point :glsl vec2) x x) (#?(:h point :glsl vec2) x x) x))")
    (doseq [ext ["h" "glsl"]]
      (spit (fs/file src (str "example." ext ".in")) "#include_clothe \"lib/example.clo\"\n"))
    (let [result (invoke root "demo")]
      (assert (zero? (:exit result)) (:err result)))
    (assert (zero? (:exit (invoke dir "--config" (str config) "--check"))))
    (let [output #(slurp (fs/file src "_clothe" %))]
      (assert (str/includes? (output "count.h") "#ifndef DEMO_COUNT"))
      (assert (str/includes? (output "example.h") "Point between(double x)"))
      (assert (str/includes? (output "example.h") "lerp(point(x, x), point(x, x), x)"))
      (assert (str/includes? (output "example.glsl") "mix(vec2(x, x), vec2(x, x), x)")))
    ;; Only an exact former header section can give way to a standalone source.
    (let [output (fs/file src "_clothe/render.m")
          module (fs/file src "render.m.clo")]
      (spit module "(ns render.m {:outputs [:m]}) (defn main: int [] 0)")
      (doseq [origin ["other/render.h.clo" "lib/render.h.clo.bak"]]
        (let [text (str "// Generated by tools/clothe/generate.clj from " origin "\n")]
          (spit output text)
          (assert (str/includes? (:err (invoke root)) "Refusing to replace"))
          (assert (= text (slurp output)))))
      (spit output "// Generated by tools/clothe/generate.clj from lib/render.h.clo\n")
      (assert (zero? (:exit (invoke root))))
      (assert (str/includes? (slurp output) "int main(void)")))
    (spit config "{:demo {:roots [\"../outside\"]}}")
    (assert (str/includes? (:err (invoke root)) "project-relative"))))

(defn independent-output-tests []
  (let [body "#?@(:h [(typedef Count: unsigned)
                      (def :static count: Count 1U)]

                  :glsl [(glsl/precision highp float)
                         (def gain: \"uniform float\")]

                  :metal [(def :constant gain: float 1.0f)])
              (defn adjust: float [x: float]
                (var y: float (-> x (scale #?(:h count :glsl gain :metal gain)) (offset 2.0)))
                y)"
        compile-outputs (fn [outputs]
                          (let [source (str "(ns example {:outputs " outputs "}) " body)]
                            (compiler/compile-module (compiler/read-module source) "example.clo" {})))]
    (doseq [{:keys [kind code]} (compile-outputs [:h :glsl :metal])]
      (assert (= code (:code (first (compile-outputs [kind])))) kind)
      (assert (str/includes? code (if (= kind :h)
                                    "offset(scale(x, count), 2.0)"
                                    "offset(scale(x, gain), 2.0)")) code))))

;;——————————————————————————————————————————————————————————————————————————————
;; Shader composition and targets
;;——————————————————————————————————————————————————————————————————————————————

(defn shader-composition-tests []
  (let [glsl (compiler/dialect :glsl)
        metal (compiler/dialect :metal)
        c (compiler/dialect :c)
        emit compiler/compile-source
        local (fn [args] (str "(defn f: void [] (var p: " args ") (return))"))]
    ;; Pointers require the handler even when the enclosing type is an array.
    (doseq [args ["int*" "int* q" "(* int)" "(> int *)" "(* (fn: int []))"
                  "[(* int) 2]" "(const (* int))"]]
      (assert (re-find #"\*(?:const )?p" (emit c (local args))) args)
      (doseq [language [glsl metal (assoc c :type-handlers (:type-handlers metal))]]
        (assert (fails? #(emit language (local args))) args)))
    (doseq [source [(local "\"float *\"") "(def p: int*)"
                    "(defn f: int* [] q)" "(defn f: void [p: int*] (return))"
                    "(defn f: void [] (const p: int* q) (return))"
                    "(defn f: void [] (var x 1ULL) (return))"]]
      (assert (fails? #(emit glsl source)) source))
    (assert (str/includes? (emit glsl (local "[float 2]")) "float p[2];"))
    (assert (str/includes? (emit metal "(defn f: void [p: \"device Pair *\"] (return))")
                           "device Pair * p"))
    (doseq [kind [:glsl :metal :h]]
      (assert (fails? #(emit (compiler/dialect kind) "(defn ^:constructor f: void [] (return))"))))
    (assert (str/includes? (emit c "(defn ^:constructor f: void [] (return))")
                           "__attribute__((constructor))"))))

(defn shader-target-tests []
  (let [emit #(compiler/compile-source (compiler/dialect %1) %2)]
    (assert (str/includes? (emit :c "(defn precision: int [] 6)
                                    (defn digits: int [] (precision))")
                           "return precision();"))
    (assert (str/includes? (emit :glsl "##(when (defined GL_ES) (glsl/precision mediump float))
                                       (def uv: \"in vec2\")")
                           "precision mediump float;"))
    (assert (= "#if (__VERSION__ >= 130)\n#define textureCube texture\n#endif\nuniform float gain;\n"
               (emit :glsl "##(when (>= __VERSION__ 130) ##(define textureCube texture))
                            (def gain: \"uniform float\")")))
    (assert (fails? #(emit :glsl "(precision highp float) (def uv: \"in vec2\")"))))
  (let [source "(ns shader {:outputs [:glsl :metal]})
                (def #?(:glsl :const :metal :constant) k: float 1.0)
                (defn f: float [x: float] (#?(:glsl atan :metal atan2) x k))"
        [glsl metal] (compiler/compile-module (compiler/read-module source) "shader.clo" {:standalone true})]
    (assert (= "shader.glsl" (:filename glsl)))
    (assert (= "shader.metal" (:filename metal)))
    (assert (str/includes? (:code glsl) "const float k = 1.0;"))
    (assert (str/includes? (:code metal) "constant float k = 1.0;"))
    (assert (str/includes? (:code glsl) "return atan(x, k);"))
    (assert (str/includes? (:code metal) "return atan2(x, k);")))
  (let [compile-one (fn [source]
                      (first (compiler/compile-module (compiler/read-module source) "shader.clo" {})))
        metal "(ns shader {:outputs [:metal]}) "
        {:keys [filename code]}
        (compile-one (str metal
                          "##(include :<> \"metal_stdlib\")
                           ##(_include \"adapter.metal\")
                           (defstruct V [pos: float4 #[position]])
                           (defn :fragment sampleColor: float4
                             [v: V #[stage_in],
                              tex: <texture2d float> #[(texture 0)]]
                             (tex.read (uint2 v.pos.xy)))"))]
    (assert (= "shader.metal" filename))
    (let [emit #(compiler/compile-source (compiler/dialect :metal) (str % " (defn f: int [] 0)"))
          source "#?(:metal (defstruct V [p: float4 #[position] #[invariant]])
                     :m (defn draw: void [] #[obj :draw]) :py (get a #[:, 2]))"]
      (assert (str/includes? (emit source) "float4 p [[position]] [[invariant]];"))
      (assert (= (emit "(defstruct V [p: float4 #[position]])")
                 (emit "(defstruct V [^{:metal \"position\"} p: float4])")))
      (doseq [fields ["#[position] p: float4" "p #[position] : float4" "p: float4 #[]"
                      "p: float4 #[(texture -1)]" "p: float4 #[(texture 1 2)]"
                      "p q: float4 #[position]" "p: float4 #[\"position\"]"]]
        (assert (fails? #(emit (str "(defstruct V [" fields "])"))) fields)))
    (doseq [part ["#include <metal_stdlib>" "#_include \"adapter.metal\""
                  "float4 pos [[position]];" "fragment float4 sampleColor(V v [[stage_in]]"
                  "texture2d<float> tex [[texture(0)]]" "return tex.read(uint2(v.pos.xy));"]]
      (assert (str/includes? code part) code))
    (assert (str/includes? (:code (compile-one "(ns shader {:outputs [:glsl]})
                                                (defn f: double [x: double] (abs x))"))
                           "double f(double x)"))
    (doseq [source [(str metal "##(_include :<> \"adapter.metal\") (defn f: void [] (return))")
                    (str metal "##(_include \"guide.glsl\") (defn f: float [] 0.0)")
                    (str metal "##(include \"guide.glsl\") (defn f: float [] 0.0)")
                    "(ns shader {:outputs [:glsl]}) ##(_include \"guide.metal\") (defn f: float [] 0.0)"
                    "(ns host {:outputs [:c]}) ##(_include \"shader.glsl\") (defn f: int [] 0)"
                    (str metal "(defstruct V [^{:metal \"texture(0)]]\"} pos: float4])")
                    "(ns shader {:outputs [:glsl]}) (defn f: float [^{:metal \"position\"} x: float] x)"
                    "(ns shader {:outputs [:metal :glsl]}) (defn f: float [] (discard))"]]
      (assert (try (compile-one source) false (catch clojure.lang.ExceptionInfo _ true))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Conditionals and member access
;;——————————————————————————————————————————————————————————————————————————————

(defn cond-tests []
  (let [emit #(compiler/emit :c (read-forms %) {})]
    (assert (= (emit "(defn f: int [x: int] (cond (< x 0) -1 (> x 0) 1 :else 0))")
               (emit "(defn f: int [x: int] (if (< x 0) -1 (if (> x 0) 1 0)))")))
    (assert (= (emit "(defn f: void [x: int] (cond (< x 0) (a) (> x 0) (b)))")
               (emit "(defn f: void [x: int] (if (< x 0) (a) (when (> x 0) (b))))")))
    (doseq [body ["(cond)" "(cond true 1)" "(cond :else 1 true 2)" "(cond true 1 :else)"]]
      (assert (try (emit (str "(defn f: int [] " body ")")) false
                   (catch clojure.lang.ExceptionInfo _ true))))))

(defn member-access-tests []
  (let [emit (fn [d body] (compiler/compile-source d (str "(defn f: int [] " body ")")))
        swift (compiler/load-language "swift")]
    (doseq [kind [:c :cpp :m :mm :h]]
      (assert (str/includes? (emit (compiler/dialect kind) "(get p ->width)") "p->width")))
    (doseq [d [swift (compiler/dialect :glsl) (compiler/dialect :metal)]]
      (assert (str/includes? (emit d "(-> (get-in p [.values 0]) scale)") "scale(p.values[0])"))
      (doseq [body ["p->width" "(get p ->width)" "(get-in p [.view ->width])"
                    "(set! p ->width 2) 1" "(set-in! p [0 ->width] 2) 1"]]
        (let [error (try (emit d body) nil (catch clojure.lang.ExceptionInfo e e))]
          (assert (= (str "Pointer member access is unavailable in " (:id d)) (ex-message error)) body)
          (assert (:col (meta (:form (ex-data error)))) body))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Language boundaries
;;——————————————————————————————————————————————————————————————————————————————

(defn type-boundary-tests []
  (let [emit (fn [kind source] (compiler/emit kind (read-forms source kind) {}))
        cpp ["(defn f: void [v: View&] (return))"
             "(defn f: void [v: (& View)] (return))"
             "(defn f: void [v: (> View const &)] (return))"
             "(defn f: void [v: (Box int)] (return))"
             "(defn f: void [v: (std::vector int)] (return))"]
        scoped ["(defn f: void [v: gfx::Point] (return))"]
        objc ["(defn f: void [v: (id Texture)] (return))"
              "(defn f: void [v: (objc/weak id)] (return))"
              "(defn f: void [v: (> Texture objc/strong *)] (return))"]]
    (doseq [kind [:c :cpp :m :mm :h :metal :glsl]
            [supported forms] [[#{:cpp :mm :h} cpp] [#{:m :mm :h} objc]
                               [#{:cpp :mm :h :metal} scoped]]
            source forms]
      (if (supported kind)
        (assert (seq (emit kind source)) [kind source])
        (assert (fails? #(emit kind source)) [kind source])))
    (doseq [kind [:mm :h]]
      (assert (str/includes? (emit kind "(defn make: View* [] (cpp/new View #[window :contentView]))")
                             "return new View([window contentView]);"))
      (assert (= "using Items = std::vector<id<Texture>>;\n"
                 (emit kind "(using Items: (std::vector (id Texture)))"))))
    (doseq [kind [:c :m]]
      (assert (fails? #(emit kind "(defn f: int [] (std::max 1 2))"))))))

(defn substitution-tests []
  (let [header "#clothe
                {:langs [                    :swift   :java]
                 :subs  {sj/bool            [Bool     boolean]
                         :sj/mutable        [:var     nil]
                         (sj/eq a b)        [(= a b)  (call a .equals b)]}
                 :opts  {:swift {:auto-arg-labels? false}}}"
        body "(defclass Sample [:sj/mutable active: sj/bool = false]
                (same: sj/bool [x y: String] (return (sj/eq x y))))"
        module (compiler/read-module (str header "\n" body))
        outputs (compiler/compile-module module "Sample.clo" {:standalone true})
        [swift java] (map :code outputs)]
    (assert (= ["Sample.swift" "Sample.java"] (map :filename outputs)))
    (assert (= 7 (:row (meta (first (get-in module [:forms :swift]))))))
    (assert (str/includes? swift "var active: Bool = false"))
    (assert (str/includes? swift "func same(_ x: String, _ y: String) -> Bool"))
    (assert (str/includes? swift "return (x == y)"))
    (assert (str/includes? java "boolean active = false;"))
    (assert (str/includes? java "return x.equals(y);"))
    (assert (fails? #(compiler/read-module (str header " (sj/eq x)")))))
  (let [source "#clothe
                {:langs [      :glsl :metal]
                 :subs  {vec2 [vec2  float2]}}
                (defn unit: vec2 [] (vec2 1.0))"
        [glsl metal] (compiler/compile-module (compiler/read-module source) "unit.clo" {})]
    (assert (str/includes? (:code glsl) "vec2 unit("))
    (assert (str/includes? (:code metal) "float2 unit("))
    (assert (str/includes? (:code glsl) "return vec2(1.0)"))
    (assert (str/includes? (:code metal) "return float2(1.0)")))
  (doseq [bad ["{:langs [:java :java]}" "{:langs [:swift] :opts {:java {}}}"
               "{:langs [:swift] :subs [[m/t Bool]]}"
               "{:langs [:swift] :subs {m/t Bool}}"
               "{:langs [:swift :java] :subs {m/t [Bool]}}"
               "{:langs [:swift] :subs {m/t [Bool boolean]}}"
               "{:langs [:swift] :subs {m/t [nil]}}"
               "{:langs [:swift] :subs {:m/k [word]}}"
               "{:langs [:swift] :subs {:bare [:var]}}"
               "{:langs [:swift] :subs {(bare x) [(f x)]}}"
               "{:langs [:swift] :subs {(m/f x) [(+ x x)]}}"
               "{:langs [:swift] :subs {(m/f x y) [(+ y x)]}}"
               "{:langs [:swift] :subs {m/f [g] (m/f x) [(g x)]}}"]]
    (assert (fails? #(compiler/read-module (str "#clothe " bad " (defclass X [])"))) bad)))

(defn dialect-tests []
  (let [failure (fn [f] (try (f) nil (catch clojure.lang.ExceptionInfo e e)))
        compile-one (fn [kind body]
                      (let [source (str "(ns example {:outputs [" kind "]}) (defn f: void [] " body ")")]
                        (:code (first (compiler/compile-module (compiler/read-module source) "example.clo" {})))))]
    (assert (= #{:c :cpp :m :mm :h :metal :glsl :cs :java :swift :py :lua :js :css :html :plist :mobileconfig} (set (keys compiler/dialects))))
    ;; A new output gets its extension and directive syntax from the same language map.
    (let [extra (-> (compiler/dialect :c)
                    (assoc :id :extra)
                    (assoc-in [:module 'pp/use] (fn [path] (str "use " path "\n"))))]
      (with-redefs [compiler/dialects (assoc compiler/dialects :extra extra)]
        (let [module (compiler/read-module "(ns demo.extra {:outputs [:extra]}) ##(use \"math\")")]
          (assert (= [{:kind :extra :filename "demo.extra" :code "use math\n"}]
                     (compiler/compile-module module "demo.extra.clo" {:standalone true}))))
        (assert (failure #(compiler/read-module "(ns demo {:outputs [:c]}) ##(use \"math\")")))))
    (assert (failure #(compiler/emit :metal (read-forms "(using-namespace metal)" :metal) {})))
    (doseq [kind [:c :m]]
      (assert (failure #(compiler/emit kind (read-forms "(using Count: int)" kind) {}))))
    (let [forms (read-forms "(defn twice: int [x: int] (+ x x))
                             (defn twice: float [x: float] (+ x x))")]
      (assert (str/includes? (compiler/emit :metal forms {}) "float twice(float x)"))
      (doseq [kind [:c :cpp :glsl]]
        (assert (= "Duplicate function in twice" (ex-message (failure #(compiler/emit kind forms {})))))))
    (doseq [kind [:m :mm :h]]
      (assert (str/includes? (compile-one kind "#[obj :draw]") "[obj draw];")))
    (doseq [kind [:cpp :mm :h]]
      (assert (str/includes? (compile-one kind "(run (fn: int [] 1))") "[=]() -> int")))
    (doseq [kind [:mm :h]]
      (assert (str/includes? (compile-one kind "(run (objc/block : int [] 1))") "^int()")))
    (assert (str/includes? (compile-one :m "(run (fn: int [] 1))") "^int()"))
    (let [call "(run #?(:m (fn: int [] 1) :mm (objc/block : int [] 1) :cpp (fn: int [] 1)))"]
      (doseq [[kind spelling] [[:m "^int()"] [:mm "^int()"] [:cpp "[=]() -> int"]]]
        (assert (str/includes? (compile-one kind call) spelling))))
    (doseq [kind [:m :mm :cpp :h]]
      (doseq [bad ["(run (fn :block : int [] 1))" "(run (fn: int :block [] 1))"
                   "(run (cpp/lambda : int [] 1))"]]
        (assert (failure #(compile-one kind bad)) [kind bad])))
    (doseq [kind [:m :cpp]]
      (assert (failure #(compile-one kind "(run (objc/block : int [] 1))"))))
    (doseq [kind [:c :cpp :glsl :metal]]
      (assert (failure #(compile-one kind "#[obj :draw]"))))
    ;; Unqualified extensions only affect the language that implements them.
    (assert (str/includes? (compile-one :glsl "(discard)") "discard;"))
    (doseq [kind [:c :h :m :mm :cpp :metal]]
      (assert (str/includes? (compile-one kind "(discard)") "discard();"))
      (let [error (failure #(compile-one kind "(glsl/precision highp float)"))]
        (assert (= '(glsl/precision highp float) (:form (ex-data error))))
        (assert (= kind (:dialect (ex-data error))))))
    (assert (str/includes? (compiler/compile-source (compiler/dialect :c)
                            "(defn using-namespace: int [] 1)
                             (defn f: int [] (using-namespace))")
                           "return using_namespace();"))
    (doseq [kind [:c :cpp :m :mm :h :glsl :metal]]
      (let [emit #(compiler/compile-source (compiler/dialect kind) %)
            body "(defn f: void [] (var local: int))"]
        (assert (str/includes? (emit (str "(def shared: int) " body)) "int shared;"))
        (assert (fails? #(emit (str "(var shared: int) " body))))
        (assert (fails? #(compile-one kind "(def local: int)")))))
    (doseq [kind [:c :m :metal :glsl], op '[yield await]]
      (let [error (failure #(compile-one kind (str "(" op " x)")))]
        (assert (= op (first (:form (ex-data error)))) [kind op])))
    (doseq [kind [:cpp :mm :h]]
      (let [emit #(compiler/compile-source (compiler/dialect kind) %)]
        (assert (str/includes? (emit "(defn f: Stream [] (await (ready)) (yield 1))")
                               "co_await ready();\n  co_yield 1;"))
        (assert (str/includes? (emit "(defn f: Task [] (await (load)))") "co_return (co_await load());"))
        (assert (str/includes? (emit "(defn f: Stream [] (yield 1) (return))") "co_return;"))
        (assert (str/includes? (emit "(defn f: int [] (run (fn: Stream [] (yield 1))) 2)")
                               "return 2;"))))
    (assert (= common/core-forms (set (filter simple-symbol? compiler/reserved))))
    (let [swift (compiler/load-language "swift")
          custom (update swift :statements dissoc 'when)
          source "(defn f: void [] (when ready (draw)))"
          error (failure #(compiler/compile-source custom source))]
      (assert (= "(await load())\n" (compiler/compile-source swift "(await (load))")))
      (assert (= "yield is unavailable in swift"
                 (ex-message (failure #(compiler/compile-source swift "(yield x)")))))
      (assert (= "when is unavailable in swift" (ex-message error)))
      (assert (= '(when ready (draw)) (:form (ex-data error))))
      (assert (str/includes? (compiler/compile-source custom "(defn f: void [] (draw))") "draw()")))
    (doseq [[kind body] [[:glsl "(discard 1)"] [:glsl "(var x: int (discard))"]
                         [:c "(dotimes i (return))"] [:c "(when true)"]
                         [:c "(when true (break))"] [:c "(:simple)"]]]
      (assert (failure #(compile-one kind body))))
    ;; A test-only dialect change must affect C++ without changing the C backend.
    (let [body "(const n 2) (var x 0) (dotimes [i n] (when (= i 1) (set! x i)))"
          expected (compile-one :c body)]
      (assert (= expected (compile-one :cpp body)))
      (with-redefs [compiler/dialects (update-in compiler/dialects [:cpp :statements] dissoc 'when)]
        (assert (= expected (compile-one :c body)))
        (assert (= 'when (first (:form (ex-data (failure #(compile-one :cpp body)))))))))))

;;——————————————————————————————————————————————————————————————————————————————
;; Conversions and assignments
;;——————————————————————————————————————————————————————————————————————————————

(defn conversion-tests [dir]
  ;; A host may define these names itself. The compiler never chooses a vector helper.
  (let [forms (read-forms "(defn f: vec2 [p: vec2, x: double] (mix (* p x) p x))")]
    (doseq [target [:c :glsl]]
      (assert (str/includes? (compiler/emit target forms {}) "mix((p * x), p, x)"))))
  (let [forms (read-forms "(defn f: double [x: double] (mix (sin x) 1.0 x))")]
    (assert (str/includes? (compiler/emit :c forms {:standalone true}) "mix(sin(x), 1.0, x)")))
  (let [forms (read-forms "(defn f: double [p: Rotation] p.x)")]
    (doseq [target [:c :glsl]]
      (assert (str/includes? (compiler/emit target forms {}) "return p.x;"))))
  ;; These forms all have a native spelling. Some require a diagnostic from the host.
  (doseq [body ["(defn f: void [] (run (fn: int [] 1.5)))"
                "(defn f: Pair [] (init : Other 0))"
                "(defn f: void [] (call-in handlers [0.5 .update]))"
                "(defn write: void [p: (* float)] (set! *p 1f))
                (defn f: void [p: (* (const float))] (write p))"
                "(defn f: int [a: [int 3]] (get-in a [.x]))"
                "(defn f: int [a: [int 3]] (get-in a [0 1]))"
                "(defn f: int [a: [int 3]] (get a 0.5))"
                "(defn f: int [a: [int 2 2]] (var p: (* [int 3]) a) 0)"
                "(defn f: int [a: [(const int) 2 2]] (var p: (* [int 2]) a) 0)"
                "(defn f: int [] (var a: [int 2] [1 2.0]) (get a 0))"
                "(defn f: void [a: [float 3]] (set! a 0 1f))
                (defn g: void [x: [(const float) 3]] (f x))"
                "(defn f: int [a: [int 3]] (get a 0))
                (defn g: int [x: [int 2]] (f x))"
                "(defn f: int [] (bit-not (unsigned 1)))"
                "(defn f: void [] (log-value 1)) (defn g: int [] (f))"
                "(defn f: int [] (get-in table [0 1.0]))"
                "(defn f: void [n: size_t] (dotimes [i: int, n] (break)))"
                "(defn f: void [n: int] (dotimes [i: size_t, n] (break)))"
                "(defn f: int [n: int] (var :static x: int n) x)"
                "(defn f: int [] (var :static x: int (next-value)) x)"]]
    (assert (seq (compiler/emit :m (read-forms body) {})) body))
  (let [emit #(compiler/emit :c (read-forms %) {})
        code (emit "(def :static initial: unsigned 0)
                    (defn next-count: unsigned [x: unsigned] (+ x 1))
                    (defn probe: double []
                      (var x: unsigned 0)
                      (var a: [unsigned 2] [0 1])
                      (const step: float 1)
                      (when initial (return 0))
                      (var i: unsigned 0)
                      (while (< i (next-count 1))
                        (set! i (+ i (get a 1))))
                      (+ x i step))")
        source (fs/file dir "conversions.c")
        exe (fs/file dir "conversions")]
    (doseq [line ["static unsigned initial = 0;" "unsigned x = 0;" "float step = 1;"
                  "unsigned i = 0;" "next_count(1)" "return 0;"]]
      (assert (str/includes? code line) code))
    (spit source (str code "int main(void) { return probe() != 3; }\n"))
    (doseq [lang ["c" "c++"]]
      (run {} "clang" "-x" lang "-Wall" "-Werror" source "-o" exe)
      (run {} exe))
    (doseq [bad ["(defn f: int [p: int*] (get p 0.5))"
                 "(defn f: int [p: int*] (get p 0)) (defn g: int [] (f 1.5))"
                 "(defn f: int* [] 1.5)"]]
      (spit source (emit bad))
      (let [{:keys [exit err]} (p/shell {:continue true :shutdown p/destroy :err :string}
                                        "clang" "-fsyntax-only" (str source))]
        (assert (and (pos? exit) (str/includes? err "error:")) err)))))

(defn assignment-tests [dir]
  ;; Host compilers decide which assignments are legal. Clothe must emit them all.
  (doseq [body ["(defn f: int [] (const saved 0) (set! saved 1) saved)"
                "(defn f: int [] (set! (fetch) 1) 0)"
                "(defn f: void [x: Pair] (set! x saved))"
                "(defn f: void [] (var x 0) (run (fn: void [] (set! x 1))))"
                "(defn f: void [] (var x 0) (run (objc/block : void [] (set! x 1))))"
                "(defn f: void [x: int&] (set! x 1))"
                "(defn f: void [x: (const Count)] (set! x.n 1))"
                "(defn f: void [a: [[(const int) 2] 3]] (set-in! a [0 1] 1))"
                "(defn f: void [x: (> float const *)] (set! x 0 1f))"
                "(defn f: void [x: (> float * const [2])] (set! x 0 NULL))"
                "(def :static scale: (const float) 1f) (defn f: void [] (set! scale 2f))"
                "(defn f: void [p: (* (const float))] (set! *p 1f))"
                "(defn f: void [p: (* (const float))] (set! #*#&(get p 0) 1f))"
                "(defn f: void [p: (* (const float))] (set! p 0 1f))"
                "(def :static p: (* (const float))) (defn f: void [] (set! p 0 1f))"
                "(defn f: void [p: (* (const camera))] (set! p->x 1f))"
                "(defn f: void [p: (* (const Pair))] (set! p->x 1))"
                "(defn f: void [a: [(const (struct point)) 3]] (set-in! a [0 .x] 1))"
                "(defn f: void [a: [(const int) 3]] (set! (get a 0) 1))"
                "(defn f: void [out: [float 4]] (set! out 0 1))"
                "(defn f: void [a: [(const int) 3]] (set! a 0 1))"
                "(defn f: void [a: (* [(const int) 2])] (set-in! a [0 1] 0))"
                "(defn f: void [a: [int 2 2]] (set! a 0 (get a 1)))"
                "(defn f: void [] (var n 2) (dotimes [i n] (break)))"
                "(defn f: int [] (var a: [(const int) 1] [1]) (set! a 0 2) (get a 0))"
                "(defn f: int [x: int] (const y: int 1) (set! y x) y)"
                "(defn f: void [out: [int 4]] (set! out 0 1.0))"
                "(defn f: int [] (dotimes [i 2] (set! i 1)) 1)"
                "(defn f: int [] (var :static x 1) (set! x 1.5) x)"
                "(defn f: void [] (var row: (& (const Row)) source) (set! row.count 1))"
                "(defn f: void [state: (& (const Status))] (set! state.value 2))"
                "(defn f: void [rows: (& (const Rows))] (set-in! rows [0 .count] 7))"
                "(defn f: void [] (doseq [x: int, items] (set! x 1)))"]]
    (assert (str/includes? (compiler/emit :mm (read-forms body) {}) " = ") body))
  (let [emit #(compiler/emit :c (read-forms %) {})
        source (fs/file dir "assign.c")
        exe (fs/file dir "assign")
        code (emit "(defn advance: int [n: int]
                      (var :static count 0)
                      (const step 1)
                      (var x: int n)
                      (set! n (+ n step))
                      (set! x (+ n count))
                      (set! count (+ count 1))
                      x)")]
    (assert (str/includes? (emit "(defn f: int [] (const :API \"section\" :MORE x 1) x)")
                           "API \"section\" MORE const int x = 1;"))
    (assert (str/includes? (emit "(defn f: int [] (const j: (const int) 1) j)")
                           "const int j = 1;"))
    (doseq [kind [:c :cpp :m :mm :h :metal :glsl]]
      (assert (fails? #(compiler/compile-source (compiler/dialect kind) "(defn f: int [] (let [x 1] x))")))
      (let [text (compiler/emit kind (read-forms "(defn f: int [] (const a 1) (const b 2) (+ a b))" kind) {})]
        (assert (str/includes? text "const int a = 1;") text)
        (assert (str/includes? text "const int b = 2;") text)))
    (assert (str/includes? (emit "(defn f: void [p: int*] (const q: int* p) (set! *q 1))")
                           "int *const q = p;"))
    (spit source (str code "int main(void) { return advance(1) != 2 || advance(1) != 3; }"))
    (run {} "cc" "-std=c99" source "-o" exe)
    (run {} exe)
    (doseq [input ["(defn f: void [] (const n 1) (set! n 2))"
                   "(defn f: void [p: (> int const *)] (set! *p 2))"
                   "(defn f: void [] (var a: [int 2]) (set! a a))"]]
      (spit source (emit input))
      (let [{:keys [exit err]} (p/shell {:continue true :shutdown p/destroy :err :string}
                                        "clang" "-std=c99" "-fsyntax-only" (str source))]
        (assert (and (pos? exit) (re-find #"const|assignable" err)) err)))))

;;——————————————————————————————————————————————————————————————————————————————
;; Declaration specifiers and aliases
;;——————————————————————————————————————————————————————————————————————————————

(defn generic-tests []
  (let [swift (compiler/load-language "swift")
        emit (fn [kind source] (compiler/compile-source (compiler/dialect kind) source))
        expression (fn [kind source]
                     (example-output (compiler/dialect kind) {:context "expression" :text source}))]
    (doseq [kind [:cpp :mm :h :metal]]
      (assert (= "mode::read_only" (expression kind "mode::read-only")))
      (assert (= "ns::clock::now()" (expression kind "(ns::clock::now)")))
      (assert (= "ns::state.reset()" (expression kind "(ns::state.reset)")))
      (assert (= "ns::make<ns::Item>()" (expression kind "(<ns::make ns::Item>)")))
      (assert (= "ns::Point{x, y}" (expression kind "(init : ns::Point x y)")))
      (doseq [bad ["filter/linear" "(std/move x)" "(std.chrono/milliseconds 2)"
                   "(<std/max int> a b)" "(<Box ns/Item>)" "ns:::value" "ns::"]]
        (assert (fails? #(expression kind bad)) [kind bad])))
    (doseq [kind [:c :m :glsl]]
      (assert (fails? #(expression kind "access::read")))
      (assert (fails? #(expression kind "(std::move x)"))))
    (assert (= "texture2d<float, access::read> sample(texture2d<float, access::read> x) {\n  return x;\n}\n"
               (emit :metal "(defn sample: <texture2d float access::read>
                               [x: <texture2d float access::read>] x)")))
    (let [source "#?(:metal filter::linear :cpp std::memory_order::relaxed :c linear)"]
      (assert (= "filter::linear" (expression :metal source)))
      (assert (= "std::memory_order::relaxed" (expression :cpp source)))
      (assert (= "linear" (expression :c source))))
    (doseq [kind [:cpp :mm :h]]
      (assert (= "void use(gfx::Point &p, gfx::Point *q);\n"
                 (emit kind "(declare use: void [p: gfx::Point&, q: gfx::Point*])")))
      (assert (= "use((&gfx::point), gfx::ptr->x)" (expression kind "(use &gfx::point gfx::ptr->x)")))
      (assert (fails? #(emit kind "(using Items: (std/vector int))")))
      (assert (fails? #(emit kind "(using Item: Items/value_type)")))
      (assert (= (emit kind "(using Rows: (std::array (Box int) 2))")
                 (emit kind "(using Rows: <std::array <Box int> 2>)")))
      (assert (= "new Pair<int, float>(x, y)" (expression kind "(cpp/new <Pair int float> x y)")))
      (assert (= "obj.make<Box<int>>()" (expression kind "(<obj.make <Box int>>)")))
      (assert (= "foo->bar()" (expression kind "(foo->bar)")))
      (assert (= "using P = Box<const float *>;\n"
                 (emit kind "(using P: <Box (> float const *)>)")))
      (assert (= "p->make<int>(x)" (expression kind "(<p->make int> x)")))
      (assert (= "std::max<int>(a, b)" (expression kind "(<std::max int> a b)")))
      (assert (str/includes? (emit kind "(defn f: void [] (<run int>))") "run<int>();")))
    (assert (= "array<float, 2>{a, b}" (expression :metal "(init : <array float 2> a b)")))
    (assert (= "Box<float>(x)" (expression :metal "(<Box float> x)")))
    (assert (= "let xs: Set<Int> = Set<Int>()\n"
               (compiler/compile-source swift "(def xs: <Set Int> (<Set Int>))")))
    (assert (= "typealias ResultSet = Result<Set<Int>, Error>\n"
               (compiler/compile-source swift "(deftypealias ResultSet <Result <Set Int> Error>)")))
    (doseq [kind [:m :mm :h]]
      (assert (= "typedef NSArray<NSString *> *Names;\n"
                 (emit kind "(typedef Names: (* <NSArray NSString*>))"))))
    (doseq [kind [:c :glsl]]
      (assert (fails? #(read-forms "<Box int>" kind)))
      (assert (= '[ok] (read-forms (str "#?(:cpp <Box int> " kind " ok)") kind))))
    (doseq [bad ["#<Box int>" "<Box>" "<Box <Pair>>" "<Box <Pair int>" "<Box int]"]]
      (assert (fails? #(read-forms bad :cpp)) bad))
    (assert (fails? #(emit :m "(typedef Names: <NSArray 1>)")))
    (assert (fails? #(compiler/compile-source swift "(def x: <Set 2> nil)")))
    (doseq [kind (keys compiler/dialects)]
      (assert (= '[(< a b) (<= a b) (> a b) (>= a b) (-> x f)]
                 (read-forms "(< a b) (<= a b) (> a b) (>= a b) (-> x f)" kind)) kind))
    (assert (= "std::max<int>((a < b), (a > b))"
               (expression :cpp "(<std::max int> (< a b) (> a b))")))
    (let [[t & rest] (read-forms "<Box <Pair int>> (> x y) (bit-shift-right x 1) p->x" :cpp)]
      (assert (= 17 (:end-col (meta t))))
      (assert (= rest (read-forms "(> x y) (bit-shift-right x 1) p->x" :cpp))))))

(defn grouped-name-tests []
  (let [languages (assoc compiler/dialects :swift (compiler/load-language "swift"))
        emit (fn [kind source] (compiler/compile-source (languages kind) source))
        equivalent (fn [kind grouped expanded]
                     (assert (= (emit kind grouped) (emit kind expanded)) [kind grouped]))]
    (doseq [kind [:c :cpp :h :m :mm :glsl :metal]]
      (equivalent kind "(defn sum: float [a b c: float] (+ a b c))"
                       "(defn sum : float [a : float, b : float, c : float] (+ a b c))")
      (equivalent kind "(defn sum: float [x y: float, n: int] (+ x y n))"
                       "(defn sum: float [x: float, y: float, n: int] (+ x y n))")
      (equivalent kind "(defn f: void [] (var a b: int))"
                       "(defn f: void [] (var a: int) (var b: int))"))
    (equivalent :swift "(defn add: int [x y: int] (+ x y))"
                       "(defn add: int [x: int, y: int] (+ x y))")
    (equivalent :cpp "(defn f: void [] (var :volatile x y: int))"
                     "(defn f: void [] (var :volatile x: int) (var :volatile y: int))")
    (equivalent :h "(declare :extern a b: float*)"
                   "(declare :extern a: float*) (declare :extern b: float*)")
    (equivalent :c "(def :static a b: int)"
                   "(def :static a: int) (def :static b: int)")
    (equivalent :m "(objc/interface Pair: NSObject [a b: int])"
                   "(objc/interface Pair: NSObject [a: int, b: int])")
    (equivalent :swift "(defstruct Pair [:var x y: Int, a b: Float])"
                       "(defstruct Pair [^:var x: Int, ^:var y: Int, a: Float, b: Float])")
    (equivalent :swift "(defn f: Int [x y: Int, :by z: Int] (+ x y z))"
                       "(defn f: Int [x: Int, y: Int, :by z: Int] (+ x y z))")
    (equivalent :swift "(defn f [] (var a b: int))"
                       "(defn f [] (var a: int) (var b: int))")
    (doseq [[kind source] [[:c "(defn f: void [a a: int] (return))"]
                           [:c "(def x y: int 1)"]
                           [:c "(defn f: void [] (var x y: int) (var y: int))"]
                           [:c "(defstruct Pair [a b :])"]
                           [:glsl "(def x y: float*)"]
                           [:metal "(defn f: float [^{:metal \"stage_in\"} x y: float] x)"]
                           [:swift "(defn f [:by a b: Int] (print a))"]
                           [:swift "(defn f [_ a b: Int] (print a))"]]]
      (assert (fails? #(emit kind source)) source))))

(defn specifier-tests []
  (let [source "(ns test.h {:outputs [:h]})
                (declare :extern \"C\" :API read-count: int [])
                (declare :extern samples: [float 4])
                (def :DATA \"section\" :ALIGN slots: [int 4])
                (defn :extern \"C\" :API read-count: int []
                  (var :const step 1)
                  (var :LOCAL :volatile n 1)
                  (set! n (+ n step))
                  n)
                (defn plain: int [] 0)"
        module (compiler/read-module source)
        emit #(:code (first (compiler/compile-module module "test.h.clo" %)))
        code (emit {:standalone true})]
    (assert (= code (emit {})))
    (doseq [line ["extern \"C\" API int read_count(void);"
                  "extern float samples[4];"
                  "DATA \"section\" ALIGN int slots[4];"
                  "extern \"C\" API int read_count(void) {"
                  "  const int step = 1;"
                  "  LOCAL volatile int n = 1;"
                  "int plain(void) {"]]
      (assert (some #{line} (str/split-lines code)) code)))
  (let [source "(ns shared {:outputs [:h :glsl]})
                #?@(:h [##(include :<> \"math.h\") ##(include :<> \"stdbool.h\")])
                (defn #?@(:h [:static :inline]) half: double [x: double]
                  (* x #?(:h 0.5 :glsl 0.25)))"
        [header shader] (map :code (compiler/compile-module (compiler/read-module source) "shared.clo" {}))]
    (assert (str/includes? header "#include <math.h>\n#include <stdbool.h>") header)
    (assert (str/includes? header "static inline double half(double x)") header)
    (assert (str/includes? header "0.5"))
    (assert (str/starts-with? shader "double half(double x)") shader)
    (assert (str/includes? shader "0.25")))
  (assert (= '[[x y] z] (read-forms "#?(:c [x y]) #?@(:c [z] :h [ignored])" :c)))
  (assert (= [:glsl] (read-forms "#?(:c :glsl :glsl :c)" :c)))
  (doseq [bad ["#?()" "#?(:c)" "#?(:c a :c b)" "#?(:c a :glsl)" "#?(:c x y)" "#?@(c [a])" "#?@(:c :static)"]]
    (assert (try (read-forms bad :c) false (catch clojure.lang.ExceptionInfo _ true)) bad)))

(defn alias-tests []
  (let [source "(ns example {:outputs [:h :glsl]})
                #?(:h ##(define real double) :glsl ##(define real float))
                #?(:h ##(define blend fmax) :glsl ##(define blend max))
                (defn f: real [x: real] (blend x 2.0))
                ##(undef blend)
                ##(undef real)"
        [header shader] (map :code (compiler/compile-module (compiler/read-module source) "example.clo" {}))]
    (assert (str/starts-with? header "#define real double\n") header)
    (assert (str/starts-with? shader "#define real float\n") shader)
    (assert (str/includes? header "#define blend fmax") header)
    (assert (str/includes? shader "#define blend max") shader)
    (doseq [output [header shader]]
      (assert (str/ends-with? output "#undef real\n") output)
      (assert (str/includes? output "real f(real x)") output)
      (assert (str/includes? output "return blend(x, 2.0);") output)
      (assert (str/includes? output "#undef blend") output))))

;;——————————————————————————————————————————————————————————————————————————————
;; Test runner
;;——————————————————————————————————————————————————————————————————————————————

(defn post-test-loop-tests []
  (let [swift (compiler/load-language "swift")
        emit (fn [kind source]
               (example-output (if (= kind :swift) swift (compiler/dialect kind))
                               {:context "statement" :text source}))]
    (doseq [kind [:c :cpp :h :m :mm :glsl :metal :cs :java :js]]
      (assert (= "do {\n  step();\n} while (ready);" (emit kind "(do (step) :while ready)")) kind)
      (assert (str/includes? (emit kind "(if ok (do (step) :while ready) (stop))")
                             "} while (ready);") kind))
    (doseq [[kind source] [[:c "(do :while ready)"]
                           [:js "(do (step) :while)"]
                           [:cs "(do (step) :while ready (stop))"]
                           [:java "(do (step) :while a :while b)"]
                           [:lua "(repeat (step) :while ready)"]
                           [:swift "(repeat (step) :until done)"]
                           [:py "(do (step) :while ready)"]
                           [:cs "(cs/do-while ready (step))"]
                           [:java "(java/do-while ready (step))"]
                           [:c "(clothe/do-while (step) :while ready)"]]]
      (assert (fails? #(emit kind source)) [kind source]))
    (assert (str/includes? (emit :c "(do (continue) (break) :while false)") "break;"))))

(defn iteration-tests []
  (let [swift (compiler/load-language "swift")]
    (doseq [d (conj (vec (vals compiler/dialects)) swift)
            op '[dotimes doseq]
            :when (get-in d [:statements op])]
      (let [kind (:id d)
            emit (fn [code]
                   (compiler/compile-source d
                     (case kind
                       (:java :cs) (str "(defclass Demo (Run: void [] " code "))")
                       (:swift :lua :py :js) (str "(defn run [] " code ")")
                       (str "(defn run: void [] " code ")"))))
            [outer inner] (cond
                            (= op 'dotimes) ["i 3" "j 4"]
                            (= kind :swift) ["i rows" ":case j cols"]
                            (#{:lua :py :js} kind) ["i rows" "j cols"]
                            (#{:java :cs} kind) ["i rows" "j: int cols"]
                            :else ["i: int rows" "j: int cols"])
            loop-form #(str "(" op " [" outer " " % "] (visit i j))")
            local (case kind :swift "a: Int i" (:lua :py :js) "a i" "a: int i")
            short (str "(" op " [" outer " :when ready " inner " :while (< j i)] (visit i j))")
            nested (str "(" op " [" outer "] (when ready ("
                        op " [" inner "] (when (not (< j i)) (break)) (visit i j))))")]
        (assert (= (emit short) (emit nested)) [kind op])
        (doseq [bad [":when" ":while" (str ":let [" local "]") ":unknown x"]]
          (assert (fails? #(emit (loop-form bad))) [kind op bad]))))))

(defn method-call-tests []
  (let [source "#?(:lua camera:Apply :java this::accept)"
        emit #(example-output (compiler/dialect %1) {:context "expression" :text %2})]
    (assert (= [(symbol "camera:Apply")] (compiler/read-forms source :lua)))
    (assert (= [(symbol "this::accept")] (compiler/read-forms source :java)))
    (assert (= "this::accept" (emit :java source)))
    (assert (= "sink.target::accept" (emit :java "sink.target::accept")))
    (assert (= "camera:Apply()" (emit :lua "(camera:Apply)") (emit :lua "(call camera :Apply)")))
    (assert (= "scene.camera:Apply(pitch)" (emit :lua "(scene.camera:Apply pitch)")))
    (assert (= "get_camera():apply_now(pitch):render()"
               (emit :lua "(-> (get-camera) (call :apply-now pitch) (call :render))")))
    (assert (= "camera.Apply(\"pitch\")" (emit :lua "(call camera .Apply :pitch)")))
    (assert (= "camera[\"Apply\"]" (emit :lua "(get camera :Apply)")))
    (doseq [name ["a:" "a::" "a:::b"]]
      (assert (fails? #(compiler/read-forms name :lua)) name))
    (doseq [kind [:java :cs :py :js :c :cpp]]
      (assert (fails? #(emit kind "(camera:Apply x)")) kind))
    (doseq [kind [:lua :cs :py :js :c :m :glsl]]
      (assert (fails? #(emit kind "this::accept")) kind))
    (doseq [kind [:cpp :mm :h :metal]]
      (assert (fails? #(emit kind "sink.target::accept")) kind))
    (doseq [bad ["camera:Apply" "(camera:Apply:again)" "(lua/call camera .Apply)"]]
      (assert (fails? #(emit :lua bad)) bad)))
  (doseq [kind [:java :cs :py :js :lua]]
    (let [emit #(example-output (compiler/dialect kind) {:context "expression" :text %})]
      (assert (= "source().read().take(2)"
                 (emit "(-> (source) (call .read) (call .take 2))")
                 (emit "(call (call (source) .read) .take 2)")) kind)
      (assert (= "source().read.take(2)" (emit "(-> (source) (get .read) (call .take 2))")) kind)
      (assert (= "items.take(2)" (emit "(items.take 2)")) kind)
      (doseq [bad ["(.read x)" "(-> x .read)" "(-> x (.take 2))"]]
        (assert (fails? #(emit bad)) [kind bad])))))

(defn optional-access-tests [dir]
  (let [cs (compiler/dialect :cs)
        swift (compiler/load-language "swift")
        emit #(example-output %1 {:context "expression" :text %2})]
    (doseq [dialect [cs swift]]
      (assert (= "obj?.foo" (emit dialect "obj?.foo") (emit dialect "(get obj ?.foo)")
                 (emit dialect "(get-in obj [?.foo])")))
      (assert (= "obj?.foo(x)" (emit dialect "(obj?.foo x)") (emit dialect "(call obj ?.foo x)")
                 (emit dialect "(call-in obj [?.foo] x)")))
      (assert (= "fetch()?.foo" (emit dialect "(get (fetch) ?.foo)")))
      (assert (= "fetch()?.foo(x)" (emit dialect "(call (fetch) ?.foo x)")))
      (assert (= "(obj?.foo ?? fallback)" (emit dialect "(?? obj?.foo fallback)")))
      (assert (= "rows?[i]" (emit dialect "(get-in rows [? i])")))
      (assert (= "fetch()?.rows[i]?.foo(x)"
                 (emit dialect "(call-in (fetch) [?.rows i ?.foo] x)")))
      (doseq [bad ["(get obj ?)" "(call obj !)" "(get-in obj [])" "(get-in obj [i ?])"
                   "(get-in obj [? ?.foo])" "(call-in obj [? ? i])"]]
        (assert (fails? #(emit dialect bad)) [(:id dialect) bad])))
    (assert (= "(obj as string)?.Length" (emit cs "(get (as obj string) ?.Length)")))
    (assert (fails? #(emit cs "(cs/maybe-get (as obj string) .Length)")))
    (assert (= "rows![i]" (emit swift "(get-in rows [! i])")))
    (doseq [bad ["(get-in rows [! i])" "(call-in x [.f ?])" "x!.y" "x??.y" "(new X?.Y)"]]
      (assert (fails? #(emit cs bad)) bad))
    (when (and (fs/which "mcs") (fs/which "mono"))
      (let [source (fs/file dir "Access.cs")
            exe (fs/file dir "Access.exe")]
        (spit source
          (compiler/compile-source cs
            "(defclass Access
               (:static Volume: [float,,] [volume: [float, ,]] (return volume))
               (:static Rows: [[int,]] [] (return (cs/array [int,] 2)))
               (:static Main: int []
                 (var obj: object 42)
                 (var i 0)
                 (var text (?? (call (as obj string) ?.Substring (cs/pre-inc i)) \"ok\"))
                 (var rows (cs/array-of [text]))
                 (var size (?? (get-in rows [? i ?.Length]) 0))
                 (return (if (and (= i 0) (= size 2)) 0 1))))"))
        (run {} "mcs" "-warnaserror" (str "-out:" exe) source)
        (run {} "mono" exe)))))

(defn csharp-query-tests [dir]
  (let [emit #(compiler/compile-source (compiler/dialect :cs) %)
        wrap #(str "(defclass Query (:static Main: int [] " % "))")
        code (emit (str "(using System.Linq)"
                     (wrap "(var xs (cs/array-of [1 2 3]))
                            (var query (for [n xs :when (> n 1)
                                             m xs :when (< m n)]
                                         (+ n m)))
                            (set! (get xs 0) 0)
                            (var actual (call query .ToArray))
                            (var expected (cs/array-of [2 3 5]))
                            (var squares (-> (for [x: int, xs :when (> x 0)] (* x x))
                                             (call .ToList)))
                            (return (if (and (actual.SequenceEqual expected)
                                             (= (squares.Sum) 13)) 0 1))")))]
    (assert (str/includes? code "var query = (from n in xs where (n > 1) from m in xs where (m < n) select (n + m));"))
    (assert (str/includes? code "(from int x in xs where (x > 0) select (x * x)).ToList()"))
    (assert (str/includes? (emit (wrap "(return (call (for [x xs] x) .Count))"))
                           "return (from x in xs select x).Count();"))
    (doseq [bad ["(for [] x)" "(for (x xs) x)" "(for [x] x)" "(for [x: int] x)"
                 "(for [:when ok x xs] x)" "(for [x xs :when] x)" "(for [x xs :while ok] x)"
                 "(for [[x y] xs] x)" "(for [x xs] x y)" "(for [x xs])"
                 "(for :list [x xs] x)" "(for :array [x xs] x)"
                 "(for :set [x xs] x)" "(for :dict [x xs] {x x})"]]
      (assert (fails? #(emit (wrap (str "(var result " bad ")")))) bad))
    (when (and (fs/which "mcs") (fs/which "mono"))
      (let [source (fs/file dir "Query.cs")
            exe (fs/file dir "Query.exe")]
        (spit source code)
        (run {} "mcs" "-warnaserror" (str "-out:" exe) source)
        (run {} "mono" exe)))))

(defn csharp-tests []
  (let [emit #(compiler/compile-source (compiler/dialect :cs) %)
        text (emit "#[A] #[B C] (defclass X
                      [:readonly a b: int]
                      (:static F: void [#[Out] x: [byte], :scoped y: (ref Y)]
                        (yield :break)))")
        mixed "#?@(:cs [#[A] (defclass X [])] :m [#[obj :draw]] :py [(get a #[: 1:4])])"]
    (assert (str/includes? text "[A]\n[B, C]\nclass X"))
    (let [code (emit "#?(:cs (defclass T [p: [float,] q: [float , ,] r: [[int]] s: [[int,]]])
                         :js (def a [1, , 3]))")]
      (doseq [field ["float[,] p;" "float[,,] q;" "int[][] r;" "int[][,] s;"]]
        (assert (str/includes? code field) code)))
    (assert (str/includes? text "readonly int a, b;"))
    (assert (str/includes? text "[Out] byte[] x, scoped ref Y y"))
    (assert (fails? #(emit "(defclass X (F: void [] (let [x 1] (Visit x))))")))
    (assert (str/includes? text "yield break;"))
    (let [code (emit "(defclass X [flag: bool = false, n: int = limit]
                        (Run: bool [size: int = 4] (return (= size n))))")]
      (doseq [fragment ["bool flag = false;" "int n = limit;" "bool Run(int size = 4)" "return (size == n);"]]
        (assert (str/includes? code fragment) fragment)))
    (doseq [bad ["(defclass X [a: int :init 1])" "(defclass X (Run: void [a: int :default 1]))"
                 "(defclass X [a b: int = 1])" "(defclass X [a: int =])"]]
      (assert (fails? #(emit bad)) bad))
    (let [source "#?(:cs ##(if DEBUG) :c ##(include :<> \"math.h\"))"]
      (assert (= "#if DEBUG\n" (emit source)))
      (assert (= 'pp/include (ffirst (read-forms source :c)))))
    (assert (= "#if A\n#elif B\n#else\n#endif\n"
               (emit "##(if A) ##(elif B) ##(else) ##(endif)")))
    (assert (str/includes? (emit "(defclass X ##(if A)
                                   (Run: void [] ##(if DEBUG) (Log) ##(endif))
                                   ##(endif))")
                           "#if A\n  void Run() {\n    #if DEBUG\n    Log();\n    #endif\n  }\n  #endif"))
    (doseq [bad ["#(if DEBUG)" "#(endif)" "(cs/directive if DEBUG)"
                 "##(if)" "##(elif A B)" "##(else A)" "##(endif A)" "##(include \"a.h\")"]]
      (assert (fails? #(emit bad)) bad))
    (assert (str/includes? (emit "(defclass X (F: void [] (const n: int 3)))")
                           "const int n = 3;"))
    (assert (= (emit "(defclass X (F: void [] (dotimes [y: long, rows x data.Length] (Visit x y))))")
               (emit "(defclass X (F: void []
                        (cs/for [(var y: long 0) (< y rows) (cs/inc y)]
                          (cs/for [(var x: int 0) (< x data.Length) (cs/inc x)]
                            (Visit x y)))))")))
    (assert (= (emit "#[A] (defclass X [])") (emit mixed)))
    (assert (= '((objc/send obj :draw)) (read-forms mixed :m)))
    (assert (= "a[:, 1:4]\n" (compiler/compile-source (compiler/dialect :py) mixed)))
    (let [code (emit "(defclass :abstract :partial Hooks
                        (:public :abstract Run: void [])
                        (:static :extern Read: int [])
                        (declare :partial BeforeFaces: void [])
                        (:partial BeforeFaces: void []))")]
      (assert (str/includes? code "public abstract void Run();"))
      (assert (str/includes? code "static extern int Read();"))
      (assert (str/includes? code "partial void BeforeFaces();\n  partial void BeforeFaces() {\n  }")))
    (doseq [bad ["(defclass X (:extern F: void [] (Run)))"
                 "(defclass :abstract X (:abstract F: void [] (Run)))"
                 "(defclass X (declare :partial F: void [] (Run)))"
                 "(defclass X (declare F: void []))"
                 "#[]" "#[In]" "#[A] 1"
                 "(defclass X [x: (out int)])"
                 "(defclass X (F: void [x: (ref (out int))]))"
                 "(defclass X (F: void [:out x: int]))"
                 "(defclass X (F: void [] (dotimes [i: int] (Visit i))))"
                 "(defclass X (F: void [] (yield :break 1)))"]]
      (assert (fails? #(emit bad)) bad))))

(defn html-tests []
  (let [compile-as #(compiler/compile-source (compiler/dialect %1) %2)
        emit #(compile-as :html %)
        css "[.note {:color \"red\"} [&:hover {:color \"blue\"}]]"
        js "(def xs [1, , 3]) (def options {xs :label \"go\"})"
        page (str "[style " css "] [script {:type \"module\"} " js "] [p {:id \"x\"} 42]")]
    (assert (= (str "<style>\n" (compile-as :css css) "</style>\n"
                    "<script type=\"module\">\n" (compile-as :js js) "</script>\n"
                    "<p id=\"x\">42</p>\n")
               (emit page)))
    (let [branches (str "#?@(:html [" page "] :js [(log)])")]
      (assert (= (emit page) (emit branches)))
      (assert (= '[(log)] (read-forms branches :js))))
    (assert (= "<style>\np {\n  color: red;\n}\n</style>\n<script>\nlog(2);\n</script>\n"
               (emit "[style #?(:css [p {:color \"red\"}])] [script #?(:js (log 2))]")))
    (assert (= "<img alt=\"&quot;&amp;&lt;\" width=\"10\">\n"
               (emit "[img {:alt \"\\\"&<\" :width 10}]")))
    (assert (= "<script src=\"x.js\" defer></script>\n"
               (emit "[script {:src \"x.js\" :defer true}]")))
    (assert (= "<style>\n.note {}\n</style>\n<div class=\"note\"></div>\n"
               (emit "[style [.note]] [.note]")))
    (let [source "#?(:html [main#app>script.boot (def xs [1, , 3])] :js [(log)])"]
      (assert (= "<main id=\"app\"><script class=\"boot\">\nlet xs = [1, , 3];\n</script></main>\n"
                 (emit source)))
      (assert (= (read-forms "[(log)]" :js) (read-forms source :js))))
    (doseq [kind [:js :plist :c]]
      (assert (fails? #(read-forms "[div#app]" kind)) kind))
    (assert (= "<section><style id=\"theme\">\n.note {}\n</style></section>\n"
               (emit "[section>style#theme [.note]]")))
    (assert (= "<div class=\"big box\" id=\"main\">&lt;b&gt;<b>x</b>true42</div>\n"
               (emit "[.box#main {\"class\" \"big\"} [:fragment \"<b>\" [:raw-html \"<b>x</b>\"] true nil 42]]")))
    (assert (= "<p style=\"content: &quot;A &amp; B&quot;; padding: 0;\">ok</p>\n"
               (emit "[p {:style {:content \"\\\"A & B\\\"\" :padding 0}} \"ok\"]")))
    (assert (= "<img alt=\"\" title=\"a &amp; b\">\n"
               (emit "[img {:style {} :class [] :id nil :alt \"\" :title [\"a\" \"&\" \"b\"]}]")))
    (doseq [bad ["[a#one#two]" "[div..x]" "[a>>b]" "[div>]" "[br>span]"
                 "[style>p]" "[title>b]" "[:raw-html [b]]" "[:raw-html \"a\" \"b\"]"
                 "[:fragment {:id \"x\"}]" "[p {:style [a]}]" "[p {:style {:x (f)}}]"
                 "[p {:class [[1]]}]" "[p {:style {:color \"red\" :color \"blue\"}}]"]]
      (assert (fails? #(emit bad)) bad))
    (assert (= "<fragment>&lt;b&gt;</fragment><raw-html>&amp;</raw-html>\n"
               (emit "[:fragment [fragment \"<b>\"] [:fragment] [raw-html \"&\"]]")))
    (doseq [bad ["[<>]" "[:hiccup/raw-html \"x\"]" "[:raw-html]" "[:<>]" "[:!DOCTYPE html]" "[:button]" "[p :word]" "[a {:title :name}]" "[p {:style {:color :red}}]"
                 "[!DOCTYPE xml]" "[p] [!DOCTYPE html]" "[p [!DOCTYPE html]]"
                 "[input \"oops\"]" "[title [b]]" "[p {:id 1 \"ID\" 2}]" "[p (log)]"
                 "[script {:type \"application/json\"} (log)]" "[script \"a\" (log)]"
                 "[style \"</st\" \"yle>\"]" "[script (log \"</ScRiPt >\")]"
                 "[script \"<!--\"]" "[script (log)] [div {a}]"]]
      (assert (fails? #(emit bad)) bad))))

(defn css-at-rule-tests []
  (let [emit #(compiler/compile-source (compiler/dialect :css) %)
        query "[@media screen (or (color) (>= width \"40rem\")) [a {:margin 0}]]"
        branches (str "#?(:css " query " :html [style " query "] :js (log))")]
    (assert (= "@media screen and ((color) or (width >= 40rem)) {\n  a {\n    margin: 0;\n  }\n}\n"
               (emit branches) (emit query)))
    (assert (= (str "<style>\n" (emit query) "</style>\n")
               (compiler/compile-source (compiler/dialect :html) branches)))
    (assert (= '[(log)] (read-forms branches :js)))
    (doseq [source ["@media" "(display: \"grid\")"]]
      (assert (fails? #(read-forms source :js))))
    (doseq [[source css]
            [["[@supports (border: \"1px solid red\")]" "@supports (border: 1px solid red) {}"]
             ["[@supports (selector &:hover)]" "@supports selector(&:hover) {}"]
             ["[@supports (not (or (display: \"grid\") (display: \"flex\")))]"
              "@supports not ((display: grid) or (display: flex)) {}"]
             ["[@media (and (color) (or (hover) (pointer: \"fine\")))]"
              "@media (color) and ((hover) or (pointer: fine)) {}"]
             ["[@media (= color 8), (< 3 color), (> width \"1em\")]"
              "@media (color = 8), (3 < color), (width > 1em) {}"]
             ["[@media (min-width: \"40rem\")]" "@media (min-width: 40rem) {}"]
             ["[@media \"only screen and (color)\"]" "@media only screen and (color) {}"]
             ["[@container sidebar (> width \"30em\")]" "@container sidebar (width > 30em) {}"]
             ["[@keyframes fade [from {:opacity 0}] [to {:opacity 1}]]"
              "@keyframes fade {\n  from {\n    opacity: 0;\n  }\n  to {\n    opacity: 1;\n  }\n}"]
             ["[@layer theme (@layer base, accents)]" "@layer theme {\n  @layer base, accents;\n}"]
             ["(@custom-rule test)" "@custom-rule test;"]
             ["[@custom-rule test]" "@custom-rule test {}"]]]
      (assert (= (str css "\n") (emit source)) source))
    (doseq [bad ["[@media ()]" "[@media (and (color))]" "[@media (not (color) (hover))]"
                 "[@media (> width)]" "[@media (<= width 1 2)]" "[@media (= 0 width 1)]"
                 "[@media (color) (hover)]" "[@supports (display \"grid\")]"
                 "[@supports (display:)]" "[@supports (display: grid)]"
                 "[@supports (display: \"grid\" gap: \"1rem\")]" "[@supports (selector)]"
                 "[@supports (selector p, a)]" "(@layer ,a)" "(@layer a,,b)" "(@layer a,)"
                 "(@media (color) [p])" "(@font-face {:src \"url(a)\"})"]]
      (assert (fails? #(emit bad)) bad))))

(defn css-tests []
  (let [emit #(compiler/compile-source (compiler/dialect :css) %)
        source "#?(:css [.alert + .alert {:margin-top \"1rem\"}] :js (def x 1))"]
    (assert (= ".alert + .alert {\n  margin-top: 1rem;\n}\n" (emit source)))
    (assert (= (read-forms "(def x 1)" :js) (read-forms source :js)))
    (assert (fails? #(read-forms "[&:(not :disabled)]" :js)))
    (doseq [[source expected]
            [["button:(not :disabled)" "button:not(:disabled)"]
             ["button :(not :disabled)" "button :not(:disabled)"]
             ["button\n  :(not :disabled)" "button :not(:disabled)"]
             ["button:(not :disabled):hover" "button:not(:disabled):hover"]
             ["button:(not :disabled) :hover" "button:not(:disabled) :hover"]
             ["&:(is :hover,:focus)::before" "&:is(:hover, :focus)::before"]
             ["&:(is h1 h2, section p)" "&:is(h1 h2, section p)"]
             ["&:(not :(where .a, .b))" "&:not(:where(.a, .b))"]
             ["&:(has > img) + &" "&:has(> img) + &"]
             ["p:(nth-child \"2n+1\")" "p:nth-child(2n+1)"]
             ["a ~ b, #nav > a, .dark &" "a ~ b, #nav > a, .dark &"]
             ["\"input[type=text]\":(not :disabled)" "input[type=text]:not(:disabled)"]
             [":root, ::before, &:hover, &::after" ":root, ::before, &:hover, &::after"]]]
      (assert (= (str expected " {}\n") (emit (str "[" source " {}]"))) source))
    (let [rule "[button:(is :hover, :focus), a :hover {:opacity 0.5, :color \"blue\"}]"
          branches (str "#?(:css " rule " :html [style " rule "] :js (log))")]
      (assert (= (emit rule) (emit branches)))
      (assert (= (str "<style>\n" (emit rule) "</style>\n")
                 (compiler/compile-source (compiler/dialect :html) branches)))
      (assert (= '[(log)] (read-forms branches :js))))
    (doseq [bad ["[a,,b]" "[,a]" "[a, {}]" "[a:(is ,b)]" "[a:(not)]" "[a:(is b,)]"
                 "[a : (not b)]" "[a: (not b)]" "[a:(is (f))]" "[a {:color :red}]"
                 "[a {:color red}]" "[a {color \"red\"}]"]]
      (assert (fails? #(emit bad)) bad))
    (assert (= "@page {\n  /* page */\n  @top-right {}\n  margin: 0;\n}\n"
               (emit "[\"@page\" {} \"/* page */\" [\"@top-right\"] {:margin 0}]")))
    (doseq [bad ["[]" "[{}]" "{:color \"red\"}" "(when x [a])" "[a 1]"
                 "[a {:color nil}]" "[a {1 :red}]" "[a {:color (f)}]"
                 "[a {:color \"red\" :color \"blue\"}]"]]
      (assert (fails? #(emit bad)) bad))))

(defn check! [dir]
  (spec-tests dir)
  (post-test-loop-tests)
  (iteration-tests)
  (method-call-tests)
  (css-tests)
  (css-at-rule-tests)
  (html-tests)
  (plist-tests)
  (csharp-tests)
  (optional-access-tests dir)
  (csharp-query-tests dir)
  (java-tests/check! dir)
  (fragment-tests)
  (sibling-spacing-tests)
  (host-tests-fragments dir)
  (swift/check! dir)
  (scripts/check! dir)
  (alias-tests)
  (conversion-tests dir)
  (assignment-tests dir)
  (generic-tests)
  (grouped-name-tests)
  (specifier-tests)
  (member-access-tests)
  (type-boundary-tests)
  (substitution-tests)
  (dialect-tests)
  (independent-output-tests)
  (shader-composition-tests)
  (shader-target-tests)
  (cond-tests)
  (project-tests dir)
  (host-tests (str dir))
  (reader-tests)
  (native-attribute-tests)
  (comment-tests)
  (float-tests)
  (dependency-tests)
  (literal-binding-tests)
  (negative-tests)
  (member-tests (str dir))
  (native-call-tests (str dir))
  (native-block-tests (str dir))
  (file-format-tests dir)
  (module-tests (str dir)))

(defn main []
  (fs/with-temp-dir [dir {}] (check! dir)))
