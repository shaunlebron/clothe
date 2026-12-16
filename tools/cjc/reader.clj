(ns cjc.reader
  "Read CJC source as data. No evaluation or user-defined reader macros."
  (:require [clojure.string :as str]))

(defrecord NativeString [prefix text])
(defn native-string? [x] (instance? NativeString x))

(defrecord UnsignedLongLong [text])
(defn unsigned-long-long? [x] (instance? UnsignedLongLong x))

(defrecord FloatLiteral [text])
(defn float-literal? [x] (instance? FloatLiteral x))

;; Macro replacement preserves the radix and suffix for the native compiler.
(defrecord MacroInteger [text])
(defn macro-integer? [x] (instance? MacroInteger x))

(defn fail [loc message]
  (throw (ex-info message loc)))

;; Consume every character, including invalid input. The last alternative
;; catches an unterminated quote or a stray dispatch character at its origin.
(def token-pattern
  #"[\s,]+|;[^\r\n]*|[@L]?\"(?:[^\"\\]++|\\.)*+\"|#\?@?\(|#\(|#\[|[()\[\]{}^]|[^\s,;\"()\[\]{}^#]+|.")

(defn scanner [source]
  (let [tokens (re-matcher token-pattern source)
        row (volatile! 1)
        line-start (volatile! 0)]
    (fn next-token []
      (loop []
        (when (.find tokens)
          (let [text (.group tokens)
                start (.start tokens)
                loc {:row @row :col (inc (- start @line-start))}]
            (when (or (str/includes? text "\n") (str/includes? text "\r"))
              (let [breaks (re-matcher #"\r\n?|\n" text)]
                (while (.find breaks)
                  (vswap! row inc)
                  (vreset! line-start (+ start (.end breaks))))))
            (if (re-find #"^[\s,;]" text)
              (recur)
              [text (assoc loc :end-row @row :end-col (inc (- (.end tokens) @line-start)))])))))))

(defn string-value [text loc]
  (when (= text "\"") (fail loc "Unclosed string"))
  (str/replace (subs text 1 (dec (count text))) #"\\(u[0-9a-fA-F]{4}|.)"
    (fn [[_ escape]]
      (case escape
        "n" "\n" "t" "\t" "r" "\r" "\"" "\"" "\\" "\\"
        (if (= 5 (count escape))
          (str (char (Integer/parseInt (subs escape 1) 16)))
          (fail loc (str "Invalid string escape \\" escape)))))))

(defn number-value [text loc]
  (cond
    ;; Keep native unsigned IDs intact above Long/MAX_VALUE.
    (re-matches #"(?:0[xX][0-9A-Fa-f]+|0[0-7]*|[1-9][0-9]*)ULL" text)
    (let [digits (subs text 0 (- (count text) 3))
          hex? (re-find #"^0[xX]" digits)]
      (try (Long/parseUnsignedLong (if hex? (subs digits 2) digits)
                                   (cond hex? 16 (str/starts-with? digits "0") 8 :else 10))
           (catch NumberFormatException _ (fail loc "Unsigned integer out of range")))
      (with-meta (->UnsignedLongLong text) loc))

    (re-matches #"[+-]?(?:0[xX][0-9A-Fa-f]+|0[0-7]*|[1-9][0-9]*)" text)
    (try (Long/decode text)
         (catch NumberFormatException _ (fail loc "Integer out of range")))

    (re-matches #"[+-]?\d+(?:\.\d*)?(?:[eE][+-]?\d+)?[fF]" text)
    ;; Preserve the spelling so the target compiler rounds once, including -0f.
    (let [n (subs text 0 (dec (count text)))]
      (with-meta (->FloatLiteral (str n (when-not (re-find #"[.eE]" n) ".0") "f")) loc))

    (re-matches #"[+-]?\d+(?:\.\d*(?:[eE][+-]?\d+)?|[eE][+-]?\d+)" text)
    (let [n (parse-double text)]
      (when-not (Double/isFinite n) (fail loc "Double out of range"))
      n)

    :else (fail loc (str "Invalid number " text))))

(defn atom-value [text loc]
  (case text
    "true" true
    "false" false
    "nil" nil
    ":<>" :<>
    (cond
      (re-find #"^[@L]\"" text)
      (with-meta (->NativeString (subs text 0 1) (string-value (subs text 1) loc)) loc)
      (str/starts-with? text "\"") (string-value text loc)
      (re-find #"^[+-]?\d" text) (number-value text loc)
      (re-matches #":[A-Za-z_>-][\w>-]*" text) (keyword (subs text 1))
      ;; Keep the prefix distinct from explicit deref and addr in type positions.
      (re-matches #"\*+" text) (with-meta (symbol text) loc)
      (and (> (count text) 1) (#{\* \&} (first text)))
      (let [name (subs text 1)
            op (if (= \* (first text)) 'deref 'addr)]
        (when-not (re-matches #"[A-Za-z_][\w.>-]*" name)
          (fail loc "Expected a name or member path after * or &"))
        (let [operand (atom-value name (update loc :col inc))]
          (when-not (symbol? operand) (fail loc "Expected a pointer operand"))
          (with-meta (list op operand) (assoc loc ::prefix true))))
      (or (re-matches #"[A-Za-z_.*+!<>=&?-][\w.*+!<>=&?-]*(?:/[A-Za-z_][\w-]*)?" text)
          (= text "/"))
      (do
        (when (#{"pp/undef" "pp/define" "pp/if" "pp/when" "pp/include" "pp/_include" "pp/import"} text)
          (fail loc "Write a preprocessor directive as #(...)"))
        (when (#{"objc/send" "objc/selector"} text)
          (fail loc "Write an Objective-C message or selector as #[...]"))
        (with-meta (symbol text) loc))
      :else (fail loc (str "Unexpected token " text)))))

(def closing {"#?(" ")" "#?@(" ")" "(" ")" "#(" ")" "#[" "]" "[" "]" "{" "}"})
(def directives '{undef pp/undef extension pp/extension version pp/version define pp/define include pp/include _include pp/_include import pp/import when pp/when if pp/if})

(defn collection-value [open items loc]
  (case open
    ("#?(" "#?@(") items
    "(" (with-meta (apply list items) loc)
    "[" (with-meta items loc)
    "#[" (with-meta (cons (if (keyword? (first items)) 'objc/selector 'objc/send) items) loc)
    "{" (do
          (when (odd? (count items)) (fail loc "Expected a value for each map key"))
          (let [result (apply array-map items)]
            (when-not (= (count items) (* 2 (count result))) (fail loc "Duplicate map key"))
            (with-meta result loc)))
    "#(" (let [op (directives (first items))]
           (when-not op (fail loc "Expected #(undef ...), #(extension ...), #(version ...), #(define ...), #(include ...), #(_include ...), #(import ...), #(when ...) or #(if ...)"))
           (with-meta (cons op (next items)) loc))))

(defn span [start end]
  (assoc start :end-row (:end-row end) :end-col (:end-col end)))

(defn- select-branch [output open items loc]
  (let [pairs (partition 2 items)
        keys (map first pairs)
        splice? (= open "#?@(")]
    (when-not (and (seq items) (even? (count items)) (every? keyword? keys)
                   (apply distinct? keys) (or (not splice?) (every? (comp vector? second) pairs)))
      (fail loc "Expected distinct output keywords paired with forms, or vectors for #?@"))
    (if-let [[_ body] (first (filter #(= output (first %)) pairs))]
      (if splice? body [body])
      [])))

(defn read-forms [source & [output]]
  (let [next-token (scanner source)]
    (letfn [(form [[text loc]]
              (cond
                (closing text) (group text loc)
                (= text "^")
                (let [[annotation :as token] (next-token)
                      attrs (if (= "{" annotation)
                              (form token)
                              (do
                                (when-not (#{":dllimport" ":constructor"} annotation)
                                  (fail loc "Expected declaration metadata"))
                                {(keyword (subs annotation 1)) true}))
                      [name end] (next-token)
                      x (when name (atom-value name end))]
                  (when (and (= "{" annotation) (not= #{:metal} (set (keys attrs))))
                    (let [names (:attributes attrs)]
                      (when-not (and (= #{:attributes} (set (keys attrs))) (vector? names) (seq names)
                                     (every? simple-symbol? names))
                        (fail loc "Expected ^{:attributes [name ...]}"))))
                  (when-not (simple-symbol? x) (fail loc "Expected a name after metadata"))
                  (with-meta x (merge (span loc end) attrs)))
                :else (atom-value text loc)))
            (append-form [items [text loc :as token]]
              (if (#{"#?(" "#?@("} text)
                (into items (select-branch output text (group text loc) loc))
                (conj items (form token))))
            (group [open start]
              (let [close (closing open)]
                (loop [items []]
                  (let [[text loc :as token] (next-token)]
                    (cond
                      (nil? token) (fail start (str "Unclosed " open ", expected " close))
                      (= text close) (collection-value open items (span start loc))
                      (#{")" "]" "}"} text) (fail loc (str "Expected " close ", got " text))
                      (and (= open "#(") (= 2 (count items)) (= 'define (first items))
                           (re-matches #"(?:0[xX][0-9A-Fa-f]+|0[0-7]*|[1-9][0-9]*)[uU]?" text))
                      (recur (conj items (with-meta (->MacroInteger text) loc)))
                      :else (recur (append-form items token)))))))]
      (loop [forms []]
        (if-let [token (next-token)]
          (if (= output ::header) [(form token)] (recur (append-form forms token)))
          forms)))))
