(ns cjc.survey
  "Inventory standalone native sources. Report file-level signals, not parser coverage."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

(def root (-> *file* fs/canonicalize fs/parent fs/parent fs/parent))
(defn native-paths []
  (let [files (:out (p/shell {:dir root :out :string :shutdown p/destroy}
                             "git" "ls-files" "-z"))]
    (filter #(re-find #"(?i)\.(c|h|cc|cpp|cxx|hh|hpp|hxx|m|mm|inc|inl)$" %)
            (str/split files #"\u0000"))))

(defn exclusion [path]
  (cond
    (fs/sym-link? (fs/path root path)) :alias
    (#{"src/_common/bake_sample.h" "src/_common/resolution.h" "src/_common/resolution_table.h"} path) :generated
    (re-find #"^tools/cjc/(?:manifold/)?reference(?:_\w+)?\.h$" path) :reference))

;; Preserve line numbers so each hit can be checked against the source.
(defn blank [s] (str/replace s #"[^\n]" " "))
(defn strip-embedded [s]
  ;; Skip entire Emscripten invocations, including native arguments. Their
  ;; JavaScript syntax would otherwise count as C loops, casts and arrays.
  (let [m (re-matcher #"\bEM_(?:JS|ASM\w*)\s*\(" s)]
    (loop [start 0 result ""]
      (if (.find m start)
        (let [end (loop [i (.end m) depth 1]
                    (cond
                      (zero? depth) i
                      (= i (count s)) (throw (ex-info "Unclosed Emscripten call" {:offset (.start m)}))
                      :else (recur (inc i) (+ depth (case (nth s i) \( 1 \) -1 0)))))]
          (recur end (str result (subs s start (.end m))
                          (blank (subs s (.end m) (dec end))) ")")))
        (str result (subs s start))))))

(defn clean [text]
  (-> text
      (str/replace #"(?ms)^/(?:/|\*) BEGIN GENERATED from [^\n]+\n.*?^/(?:/|\*) END GENERATED from [^\n]+" blank)
      (str/replace #"(?s)/\*.*?\*/|//[^\n]*|\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*'" blank)
      strip-embedded))

;; A signal can be a partial proxy. For example adjacent brackets also
;; occur in nested Objective-C messages. Inspect hits before proposing syntax.
(def signals
  [[:struct #"\bstruct\b"]
   [:typedef #"\btypedef\b"]
   [:enum #"\benum\b"]
   [:union #"\bunion\b"]
   [:unsigned #"\b(?:unsigned|uint(?:8|16|32|64)_t|uintptr_t|size_t)\b"]
   [:const #"\bconst\b"]
   [:arrow #"->\s*\w"]
   [:index #"\b[A-Za-z_]\w*\[[^\]\n]*\]"]
   [:multi #"\]\s*\["]
   [:float-array #"\b(?:float|double)\s+(?:const\s+)?\w+\s*\["]
   [:callbacks #"\(\s*\*+\s*\w+\s*\)\s*\("]
   [:casts #"\(\s*(?:const\s+)?(?:unsigned|int|long|float|double|char|size_t|void|u?int(?:8|16|32|64)_t|uintptr_t)\s*\**\s*\)\s*[-+*(&\w]"]
   [:compound #"(?:[+*/%|&^-]|<<|>>)="]
   [:increment #"\+\+|--"]
   [:shift #"<<|>>(?=\s*[0-9(])"]
   [:mask #"(?<!\|)\|(?!\|)|(?<![&])&(?![&])\s*(?:[~0-9]|[A-Z_]{2})|~\w"]
   [:remainder #"%(?!=)"]
   [:ternary #"\?"]
   [:for #"\bfor\s*\("]
   [:range-for #"\bfor\s*\([^;\[\n]*?[^:]:[^:]"]
   [:while #"\bwhile\s*\("]
   [:switch #"\bswitch\s*\("]
   [:goto #"\bgoto\b"]
   [:sizeof #"\bsizeof\b"]
   [:allocation #"\b(?:malloc|calloc|realloc|free|new|delete)\b"]
   [:memory #"\b(?:memcpy|memset|memcmp|memmove)\s*\("]
   [:conditional #"(?m)^\h*#\h*(?:if|ifdef|ifndef)\b"]
   [:macro #"(?m)^\h*#\h*define\h+\w+\("]
   [:attribute #"\b(?:__attribute__|__declspec|EMSCRIPTEN_KEEPALIVE)\b"]
   [:asm #"\b(?:asm|__asm__|__asm)\b"]
   [:js #"\bEM_(?:JS|ASM\w*)\b"]
   [:cpp #"\b(?:std::|namespace\b|constexpr\b|decltype\b|nullptr\b|template\s*<)"]
   [:template #"\btemplate\s*<"]
   [:lambda #"\[\s*[&=]?\s*\]\s*\("]
   [:lock #"\b(?:mutex|lock_guard|unique_lock|atomic|__atomic_\w+|_Thread_local|thread_local)\b"]
   [:stl #"\bstd::(?:map|set|vector|array|unique_ptr|shared_ptr|unordered_map|deque|list)\b"]
   [:objc #"@(?:selector|interface|implementation|autoreleasepool|property|protocol|class|end)|\b(?:NSObject|NSString|NSWindow|NSEvent|SEL|IMP)\b|id<"]
   [:block #"[:,]\s*\^\s*(?:\(|\{|[a-zA-Z_])"]
   [:graphics #"\b(?:gl[A-Z]\w*|GL_\w+|MTL\w+|CAMetalLayer)\b"]])

(defn hits [text]
  (into {} (for [[feature regex] signals
                 :let [m (re-matcher regex text)]
                 :when (.find m)]
             [feature (inc (count (re-seq #"\n" (subs text 0 (.start m)))))])))

(defn survey []
  (let [paths (native-paths)
        rows (into (sorted-map)
                   (for [p paths :when (not (exclusion p))]
                     [p (hits (clean (slurp (fs/file root p))))]))]
    (println (count paths) "tracked paths," (count rows) "included," (frequencies (keep exclusion paths)))
    (case (first *command-line-args*)
      "--files" (doseq [[path found] rows]
                  (println path (str/join " " (sort (map name (keys found))))))
      "--excluded" (doseq [p paths :when (exclusion p)] (println (name (exclusion p)) p))
      nil (let [plain (for [[path found] rows
                            :when (not (or (re-find #"\.(?:cc|cpp|cxx|m|mm|hpp|hh|hxx)$" path)
                                           (some found [:cpp :objc :js :range-for :lambda :block])))]
                        found)]
            (println (str "signal | all | without C++, Objective-C or JS markers (" (count plain) " files)"))
            (doseq [[feature] signals]
              (println (name feature) (count (filter feature (vals rows))) (count (filter feature plain)))))
      (doseq [key *command-line-args*]
        (assert (some #(= (keyword key) (first %)) signals) (str "Unknown signal " key))
        (doseq [[path found] rows :let [line (found (keyword key))] :when line]
          (println key (str path ":" line)))))))

(when (= *file* (System/getProperty "babashka.file")) (survey))
