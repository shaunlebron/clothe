(ns cjc.generate
  "Refresh resolution and the marked camera and projection functions."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def here (fs/parent (fs/canonicalize *file*)))
(def root (fs/parent (fs/parent here)))
(load-file (str (fs/path here "compile.clj")))
(require '[cjc.compile :as compile]
         '[cjc.compiler :as compiler])

(def options {:externs '{flex-stereo-forward [vec2 vec3] flex-stereo-inverse [vec3 vec2]}})
(def projection "src/_common/projection.clj")
(def camera-headers ["src/_common/endpoint.h" "src/_common/zoom.h"
                     "src/_common/billboard.h" "src/_common/guide.h"
                     "src/_common/stock_fit.h" "src/_common/projection.h"])

;; Aim.h supplies these declarations, state variables and external entry points.
(def aim-options
  {:native-types '#{Position Rotation Object View _Bool}
   :native-globals '#{changing wallTurn extendedLook originalMin originalMax lastRay tracked
                      finalView keepAim spring departure flexActive}
   :exports '#{GravityHeld AimJump CompareTurn TurnDelta}})

(defn replace-block [source text code]
  (let [marker (if (str/includes? text (str "/* BEGIN GENERATED from " source " */"))
                 #(str "/* " % " GENERATED from " source " */")
                 #(str "// " % " GENERATED from " source))
        begin (marker "BEGIN")
        end (marker "END")
        i (str/index-of text begin)
        j (str/index-of text end)]
    (when-not (and i j (< i j) (= i (str/last-index-of text begin)) (= j (str/last-index-of text end)))
      (throw (ex-info "Expected one ordered pair of generation markers" {:source source})))
    (str (subs text 0 i) begin "\n" code (subs text j))))

(defn header-code [header options]
  (let [source (str header ".cjc")
        module (compiler/read-module (slurp (fs/file root source)))]
    (when-not (= [:c-header] (:outputs module))
      (throw (ex-info "Expected one camera header" {:source source})))
    (:code (first (compiler/compile-module module source options)))))

(defn camera-code [header options]
  (header-code header (cond-> (assoc options :standalone true :gnu89? true)
                        (= header "src/_common/projection.h")
                        (assoc :native-types '#{flex-vec2 flex-vec3}))))

(defn outputs []
  (let [source (fs/file root projection)
        module (compiler/read-module (slurp source))
        shared (compiler/compile-module module source options)
        film (compiler/emit :glsl (:forms module) (assoc options :only '#{flex-sphere}))]
    (when-not (= #{:c-header :glsl} (set (:outputs module)))
      (throw (ex-info "Projection requires both :c-header and :glsl" {})))
    (vec (concat (for [{:keys [filename code]} shared]
                    [(str "src/_common/" filename) projection code])
                  [["src/_common/visibility.h" "src/_common/visibility.h.cjc"
                    (header-code "src/_common/visibility.h" {:gnu89? true})]
                   ["film/web/vertex.glsl" projection film]
                   ["src/manifold/Aim.h" "src/manifold/Aim.h.cjc"
                    (header-code "src/manifold/Aim.h" aim-options)]]
                  (for [header camera-headers]
                    [header (str header ".cjc") (camera-code header {})])))))

(defn refresh [check?]
  (doseq [source ["resolution.h.cjc" "bake_sample.h.cjc"]
          :let [dir (fs/path root "src/_common")]]
    (compile/compile! (fs/file dir source) dir (if check? #{"--check"} #{})))
  ;; The shared and CPU-only projection modules both contribute to projection.h.
  (doseq [[name sections] (group-by first (outputs))
          :let [original (slurp (fs/file root name))
                updated (reduce (fn [text [_ input code]]
                                  (assert (seq code) name)
                                  (replace-block input text code))
                                original sections)]
          :when (not= original updated)]
    (when check?
      (throw (ex-info (str "Stale " name ". Run bb tools/cjc/generate.clj") {})))
    (spit (fs/file root name) updated)
    (println "Updated" name)))

(when (= *file* (System/getProperty "babashka.file"))
  (case (vec *command-line-args*)
    [] (refresh false)
    ["--check"] (refresh true)
    (throw (ex-info "Usage: bb tools/cjc/generate.clj [--check]" {}))))
