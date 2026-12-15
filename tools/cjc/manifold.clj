(ns cjc.manifold
  "Compare Manifold Garden's freestanding camera with a replacement Aim.h."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]))

(def here (fs/parent (fs/canonicalize *file*)))
(def src (fs/path (fs/parent (fs/parent here)) "src/manifold"))

(defn camera [dir mode aim]
  ;; Match launcher.manifold/assemble. No retail files or game session needed.
  (:out (p/shell {:dir dir :out :string :shutdown p/destroy}
                 "clang" "-target" "x86_64-pc-windows-msvc" "-S" "-O2"
                 (str "-DAIM_DIRECTION=" aim) (str "-D" mode "=1") "-DOVERSIZED=0"
                 "-fno-math-errno" "-ffreestanding" "-fno-asynchronous-unwind-tables"
                 "camera.c" "-o" "-")))

(defn compare-aim [candidate]
  (fs/with-temp-dir [dir {}]
    (doseq [file (concat (fs/glob src "*.h") [(fs/path src "camera.c")])]
      (fs/copy file (fs/path dir (fs/file-name file))))
    (spit (fs/file dir "Aim.h") candidate)
    (doseq [mode ["PLAY" "GRAVITY"] aim [0 1]]
      (let [reference (camera src mode aim)
            actual (camera dir mode aim)]
        (assert (and (seq reference) (= actual reference)) (str "Camera mismatch " mode " " aim))
        (println mode aim "Win64 camera assembly identical")))))

(when (= *file* (System/getProperty "babashka.file"))
  (compare-aim (slurp (or (first *command-line-args*) (fs/file src "Aim.h")))))
