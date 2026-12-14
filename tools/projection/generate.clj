(ns projection.generate
  "Refresh only the marked math in the checked-in C and shader sources."
  (:require [babashka.fs :as fs] [clojure.string :as str]))

(def here (fs/parent (fs/canonicalize *file*)))
(def root (fs/parent (fs/parent here)))
(load-file (str (fs/path here "compiler.clj")))
(require '[projection.compiler :as compiler])

(def options {:externs '{flex-stereo-forward [vec2 vec3] flex-stereo-inverse [vec3 vec2]}})
(def source (fs/file root "src/_common/projection.clj"))
(def begin "// BEGIN GENERATED from src/_common/projection.clj")
(def end "// END GENERATED from src/_common/projection.clj")

(defn replace-block [text code]
  (let [i (str/index-of text begin)
        j (str/index-of text end)]
    (when-not (and i j (< i j) (= i (str/last-index-of text begin)) (= j (str/last-index-of text end)))
      (throw (ex-info "Expected one ordered pair of projection markers" {})))
    (str (subs text 0 i) begin "\n" code (subs text j))))

(def primitives '#{flex-latitude flex-sphere flex-panini-forward flex-panini-inverse})

(defn outputs []
  (let [input (slurp source)]
    (mapv (fn [[name target only]]
            (let [original (slurp (fs/file root name))
                  code (compiler/generate target input (assoc options :only only))]
              (assert (seq code) name)
              [name original (replace-block original code)]))
          [["src/_common/projection.h" :c primitives]
           ["src/_common/projection.glsl" :glsl primitives]
           ["film/web/vertex.glsl" :glsl '#{flex-sphere}]])))

(defn refresh [check?]
  (doseq [[name original updated] (outputs) :when (not= original updated)]
    (when check?
      (throw (ex-info (str "Stale " name ". Run bb tools/projection/generate.clj") {})))
    (spit (fs/file root name) updated)
    (println "Updated" name)))

(when (= *file* (System/getProperty "babashka.file"))
  (case (vec *command-line-args*)
    [] (refresh false)
    ["--check"] (refresh true)
    (throw (ex-info "Usage: bb tools/projection/generate.clj [--check]" {}))))
