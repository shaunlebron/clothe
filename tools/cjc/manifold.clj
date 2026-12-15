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
          (for [mode ["STARTUP" "SAVE" "RESUME" "REAR" "CUBE" "LIVE" "SESSION" "SWEEP" "PORTAL" "WRAP"]]
            [mode 0 0])
          [["SWEEP" 0 1]]))

(defn check-channel [dir]
  ;; The Windows camera and the Metal plug-in exchange these bytes directly.
  (let [fields {"Request" ["serial" "width" "height" "fov" "pitchSine" "gameTime" "paused"]
                "Reply" ["serial" "mask" "side" "detail" "freeze" "snapshot" "hud"]
                "Grade" ["intensity" "vignette" "brightness" "contrast"]}
        checks (concat ["Slots == 32" "TagWidth == 137" "TagHeight == 31" "GradeOffset == 56"]
                       (for [[t names] fields] (str "sizeof(" t ") == " (* 4 (count names))))
                       (for [[t names] fields [i field] (map-indexed vector names)]
                         (str "__builtin_offsetof(" t ", " field ") == " (* 4 i))))]
    (doseq [[lang assertion flags] [["c" "_Static_assert" ["-target" "x86_64-pc-windows-msvc" "-ffreestanding"]]
                                    ["c++" "static_assert" ["-std=c++17"]]]]
      (spit (fs/file dir "channel.c")
            (str "#include \"_cjc/Channel.h\"\n"
                 (apply str (for [test checks] (str assertion "(" test ", \"" test "\");\n")))))
      (apply p/shell {:dir dir :shutdown p/destroy}
             "clang" "-x" lang "-I" (str src) "-fsyntax-only" "channel.c" flags))))

(defn compare-camera []
  (fs/with-temp-dir [dir {}]
    (check-channel dir)
    (doseq [file (fs/glob src "*.h")]
      (fs/copy file (fs/path dir (fs/file-name file))))
    (fs/copy (fs/path here "manifold/reference_player.c") (fs/path dir "camera.c"))
    (fs/create-dirs (fs/path dir "_cjc"))
    (fs/copy (fs/path here "manifold/reference_camera.h") (fs/path dir "_cjc/Camera.h"))
    (spit (fs/file dir "_cjc/Aim.h") (slurp (fs/file here "manifold/reference.h")))
    (fs/copy (fs/path here "manifold/reference_face.h") (fs/path dir "_cjc/Face.h"))
    (fs/copy (fs/path here "manifold/reference_channel.h") (fs/path dir "_cjc/Channel.h"))
    (fs/copy (fs/path here "manifold/reference_hud.h") (fs/path dir "_cjc/Hud.h"))
    (doseq [[mode aim oversized] builds]
      (let [reference (camera dir mode aim oversized)
            actual (camera (fs/path src "_cjc") mode aim oversized)]
        (assert (and (seq reference) (= actual reference)) (str "Camera mismatch " [mode aim oversized]))
        (println mode aim oversized "Win64 camera assembly identical")))))

(when (= *file* (System/getProperty "babashka.file"))
  (p/shell {:shutdown p/destroy} "bb" (str (fs/path here "generate.clj")) "--manifold")
  (compare-camera))
