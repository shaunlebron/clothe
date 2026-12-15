(ns cjc.generate
  "Refresh the generated resolution header and marked projection math."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def here (fs/parent (fs/canonicalize *file*)))
(def root (fs/parent (fs/parent here)))
(load-file (str (fs/path here "compile.clj")))
(require '[cjc.compile :as compile]
         '[cjc.compiler :as compiler])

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

(defn outputs []
  (let [module (compiler/read-module (slurp source))
        shared (compiler/compile-module module source options)
        film (compiler/emit :glsl (:forms module) (assoc options :only '#{flex-sphere}))]
    (when-not (= #{:c-header :glsl} (set (:outputs module)))
      (throw (ex-info "Projection requires both :c-header and :glsl" {})))
    (mapv (fn [[name code]]
            (let [original (slurp (fs/file root name))]
              (assert (seq code) name)
              [name original (replace-block original code)]))
          (conj (mapv (fn [{:keys [filename code]}] [(str "src/_common/" filename) code]) shared)
                ["film/web/vertex.glsl" film]))))

(defn refresh [check?]
  (let [dir (fs/path root "src/_common")]
    (compile/compile! (fs/file dir "resolution.h.cjc") dir (if check? #{"--check"} #{})))
  (doseq [[name original updated] (outputs) :when (not= original updated)]
    (when check?
      (throw (ex-info (str "Stale " name ". Run bb tools/cjc/generate.clj") {})))
    (spit (fs/file root name) updated)
    (println "Updated" name)))

(when (= *file* (System/getProperty "babashka.file"))
  (case (vec *command-line-args*)
    [] (refresh false)
    ["--check"] (refresh true)
    (throw (ex-info "Usage: bb tools/cjc/generate.clj [--check]" {}))))
