(ns clothe.check
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

(def here (fs/parent (fs/canonicalize *file*)))
(defn file [path] (fs/file here path))
(load-file (str (file "compile.clj")))
(require '[cjc.reader :as reader]
         '[clothe.common :as common]
         '[clothe.compile :as clothe])

(defn fails? [f]
  (try (f) false (catch clojure.lang.ExceptionInfo _ true)))

(defn dialect-tests []
  (let [spec (load-file (str (file "c.clj")))
        custom (-> spec
                   (assoc :id :other)
                   (assoc-in [:expressions 'plus] (common/binary "+"))
                   (assoc-in [:statements 'log] (fn [x] (str "print(" (clothe/expr x) ");"))))
        emit clothe/compile-source
        sample "(defn f :- int [] (plus 1 #?(:c 2 :other 3)))"]
    (assert (str/includes? (emit custom sample) "return (1 + 3);"))
    (assert (str/includes? (emit spec sample) "return plus(1, 2);"))
    (assert (str/includes? (emit custom "(defn f :- void [] (log (plus 1 2)))") "print((1 + 2));"))
    (assert (str/includes? (emit spec "(defn f :- int [] (get-in camera [->faces i .width]))")
                           "return camera->faces[i].width;"))
    (assert (str/includes? (emit spec "(defn f :- int [] (cond ready (-> x inc) :else 0))")
                           "return (ready ? inc(x) : 0);"))
    (doseq [bad ["(plus 1)" "(when true (run))" "(set! x 1)" "(get-in x [])"
                 "(get-in x i)" "(var x (lookup)) x" "(if ready x)"]]
      (assert (fails? #(emit custom (str "(defn f :- int [] " bad ")"))) bad))))

(defn host-test [dir id prelude main command]
  (let [config (file (str (name id) ".clj"))
        d (load-file (str config))
        source (fs/file dir (str "main." (name id)))
        exe (fs/file dir "check")
        sample (:out (p/shell {:out :string :shutdown p/destroy} "bb" (str (file "compile.clj"))
                              (str config) (str (file "example.clothe"))))
        forms (reader/read-forms (slurp (file "../../src/_common/projection_shared.cjc")) id)
        latitude (first (filter #(and (seq? %) (= 'flex-latitude (second %))) forms))]
    (assert latitude)
    (assert (str/includes? sample (if (= id :c) "fmax(" "max(")))
    (assert (str/includes? sample "return sqrt("))
    (spit source (str prelude "\n" sample (clothe/compile-forms d [latitude])
                      (clothe/compile-source d "(defn width :- int []
                                               (set-in! camera [.faces (next-index) .width] 7)
                                               (get-in camera [.faces 0 .width]))")
                      main))
    (apply p/shell {:shutdown p/destroy} (concat command [(str source) "-o" (str exe)]))
    (p/shell {:shutdown p/destroy} (str exe))
    (println "Verified" (name id) "loops, reader conditionals and flex-latitude")))

(dialect-tests)
(fs/with-temp-dir [dir {}]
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
                sum_squares(-1) != 0 || positive_root(-1) != 0 ||
                fabs(flex_latitude(1, 0.5) - (atan(sinh(1.0)) + 1)/2) > 1e-12;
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
     precondition(choose(2) == 4 && choose(-2) == 2)
     precondition(sum_squares(4) == 14 && sum_squares(-1) == 0 && positive_root(-1) == 0)
     precondition(abs(flex_latitude(1, 0.5) - (atan(sinh(1.0)) + 1)/2) < 1e-12)"
    ["swiftc" "-warnings-as-errors" "-module-cache-path" (str (fs/path dir "cache"))]))
