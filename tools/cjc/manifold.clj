(ns cjc.manifold
  "Compare the production Win64 camera with its pre-CJC implementation."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]))

(def here (fs/parent (fs/canonicalize *file*)))
(def src (fs/path (fs/parent (fs/parent here)) "src/manifold"))

(defn camera [dir mode aim oversized]
  ;; Match launcher.manifold/assemble. No retail files or game session needed.
  (:out (p/shell {:dir dir :out :string :shutdown p/destroy}
                 "clang" "-target" "x86_64-pc-windows-msvc" "-S" "-O2"
                 (str "-DAIM_DIRECTION=" aim) (str "-D" mode "=1") (str "-DOVERSIZED=" oversized)
                 "-fno-math-errno" "-ffreestanding" "-fno-asynchronous-unwind-tables"
                 "camera.c" "-o" "-")))

(def builds
  (concat (for [mode ["PLAY" "GRAVITY"] aim [0 1] oversized [0 1]]
            [mode aim oversized])
          (for [mode ["REAR" "CUBE" "LIVE" "SESSION" "SWEEP" "PORTAL" "WRAP"]]
            [mode 0 0])
          [["SWEEP" 0 1]]))

(defn compare-camera []
  (fs/with-temp-dir [dir {}]
    (doseq [file (concat (fs/glob src "*.h") [(fs/path src "camera.c")])]
      (fs/copy file (fs/path dir (fs/file-name file))))
    (fs/create-dirs (fs/path dir "_cjc"))
    (spit (fs/file dir "_cjc/Aim.h") (slurp (fs/file here "manifold/reference.h")))
    (fs/copy (fs/path here "manifold/reference_face.h") (fs/path dir "_cjc/Face.h"))
    (doseq [[mode aim oversized] builds]
      (let [reference (camera dir mode aim oversized)
            actual (camera src mode aim oversized)]
        (assert (and (seq reference) (= actual reference)) (str "Camera mismatch " [mode aim oversized]))
        (println mode aim oversized "Win64 camera assembly identical")))))

(when (= *file* (System/getProperty "babashka.file"))
  (p/shell {:shutdown p/destroy} "bb" (str (fs/path here "generate.clj")) "--manifold")
  (compare-camera))
