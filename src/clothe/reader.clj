(ns clothe.reader
  "Read Clothe source as data. No evaluation or user-defined reader macros."
  (:require [clojure.string :as str]
            [clothe.comments :as comments]))

(defrecord NativeString [prefix text])
(defn native-string? [x] (instance? NativeString x))

;; Preserve each token for emission. Dimensions and bounds also need its magnitude.
(defrecord NumericLiteral [text suffix magnitude])
(defn numeric-literal? [x] (instance? NumericLiteral x))
(defn integer-literal? [x] (and (numeric-literal? x) (some? (:magnitude x))))
(defn positive-integer? [x]
  (and (integer-literal? x) (pos? (:magnitude x)) (not (str/starts-with? (:text x) "-"))))

(defn fail [loc message]
  (throw (ex-info message loc)))

;; A string segment ends at a quote or an unescaped interpolation opener.
;; Anchor the continuation so an invalid tail cannot skip source characters.
(def string-part #"(?:[^\"\\]++|\\(?!\().)*+(?:\"|\\\()")
(def string-tail (re-pattern (str "\\G" string-part)))

;; Only an attached name opens a generic. Leave <, <= and << as operators.
;; The last alternative catches stray characters at their origin.
(defn token-pattern [atom-pattern]
  (re-pattern (str #"[\s,]+|;[^\r\n]*|[@L]\"(?:[^\"\\]++|\\.)*+\"|\"" string-part
                   #"|#\?@?\(|##?\(|#\[|(?<generic><)(?=[A-Za-z_])|[()\[\]{}^]|" atom-pattern "|.")))

;; Split adjacent closers in <A <B C>>. Inside ordinary lists, > remains
;; part of a symbol. Keep -> intact even in a generic method name.
(def normal-tokens (token-pattern #"[^\s,;\"()\[\]{}^#]+"))
(def angle-tokens (token-pattern #"(?:->|[^\s,;\"()\[\]{}^#>])++"))

(defn scanner [source]
  (let [tokens (re-matcher normal-tokens source)
        row (volatile! 1)
        line-start (volatile! 0)]
    (fn next-token [& [mode]]
      (.usePattern tokens (case mode :string string-tail true angle-tokens normal-tokens))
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
            (if (and (not= mode :string) (re-find #"^[\s,]" text))
              (recur)
              [(if (and (= text "<") (.group tokens "generic")) :generic text)
               (assoc loc :end-row @row :end-col (inc (- (.end tokens) @line-start)))])))))))

(defn string-value [text loc]
  (when (= text "\"") (fail loc "Unclosed string"))
  (str/replace (subs text 1 (dec (count text))) #"\\(u[0-9a-fA-F]{4}|.)"
    (fn [[_ escape]]
      (case escape
        "n" "\n" "t" "\t" "r" "\r" "\"" "\"" "\\" "\\"
        (if (= 5 (count escape))
          (str (char (Integer/parseInt (subs escape 1) 16)))
          (fail loc (str "Invalid string escape \\" escape)))))))

(defn integer-value [text]
  (when-let [[_ digits] (re-matches #"[+-]?(0[xX][0-9A-Fa-f]+|0[0-7]*|[1-9][0-9]*)" text)]
    (let [hex? (re-find #"^0[xX]" digits)
          radix (cond hex? 16 (str/starts-with? digits "0") 8 :else 10)]
      (->NumericLiteral text nil (BigInteger. (if hex? (subs digits 2) digits) radix)))))

(defn number-value [text loc]
  (or (integer-value text)
      (when (re-matches #"[+-]?\d+(?:\.\d*(?:[eE][+-]?\d+)?|[eE][+-]?\d+)" text)
        (when-not (Double/isFinite (parse-double text)) (fail loc "Double out of range"))
        (->NumericLiteral text "" nil))))

(defn atom-value [language reserved text loc]
  (case text
    "true" true
    "false" false
    "nil" nil
    ":<>" :<>
    (cond
      (str/starts-with? text "\"") (string-value text loc)
      (re-find #"^[+-]?\.?\d" text)
      (let [handler (get-in language [:readers :number])
            value (if handler (handler language text loc) (number-value text loc))]
        (when-not value (fail loc (str "Invalid number " text)))
        (with-meta value loc))
      (re-matches #":[A-Za-z_>-][\w>-]*" text) (keyword (subs text 1))
      ;; A leading colon marks a keyword. Internal colons belong to the symbol.
      (or (re-matches #"[A-Za-z_.*+!<>=&?-][\w.*+!<>=&?-]*(?::{1,2}[A-Za-z_][\w.?!-]*)*(?:/[A-Za-z_][\w-]*)?" text)
          (= text "/"))
      (let [x (symbol text)]
        (when-let [message (or (reserved x) (reserved (namespace x)))]
          (fail loc message))
        (if-let [handler (get-in language [:readers :symbol])]
          (handler language x loc)
          (with-meta x loc)))
      :else (if-let [read-token (get-in language [:readers :token])]
              (read-token text loc)
              (fail loc (str "Unexpected token " text))))))

(def closing {:generic ">" "#?(" ")" "#?@(" ")" "(" ")" "#(" ")" "##(" ")" "#[" "]" "[" "]" "{" "}"})

(defn read-extension [language open value loc]
  (if-let [handler (get-in language [:readers open])]
    (with-meta (handler language value loc) loc)
    (fail loc (str "Reader form " open " is unavailable in " (:id language)))))

(defn read-items [language items]
  (if-let [finish (get-in language [:readers :items])] (finish items) items))

(defn collection-value [language open items loc]
  (case open
    ("#?(" "#?@(") items
    "(" (with-meta (apply list items) loc)
    "[" (vary-meta items merge loc)
    "{" (if (get-in language [:readers open])
          (read-extension language open items loc)
          (do
            (when (odd? (count items)) (fail loc "Expected a value for each map key"))
            (let [result (apply array-map items)]
              (when-not (= (count items) (* 2 (count result))) (fail loc "Duplicate map key"))
              (with-meta result loc))))
    (read-extension language open items loc)))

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

(defn read-forms [languages source output]
  (let [scan (scanner source)
        notes (volatile! (sorted-map))
        previous (volatile! nil)
        gaps (volatile! #{})
        ignored (volatile! [])
        next-token (comments/collect scan notes previous gaps)
        ;; Internal symbols can only be introduced by their reader forms.
        reserved (into {} (mapcat :reader-errors (vals languages)))]
    (letfn [(language [kind] (or (languages kind) {:id kind}))
            (form [kind [text loc]]
              (cond
                (closing text) (group kind text loc)
                (and (str/starts-with? text "\"") (str/ends-with? text "\\("))
                (interpolate kind text loc)
                (get-in (language kind) [:prefixes text])
                (let [token (next-token)]
                  (when-not token (fail loc (str "Expected a form after " text)))
                  (let [value (form kind token)]
                    (with-meta (list (get-in (language kind) [:prefixes text]) value)
                      (span loc (or (meta value) (second token))))))
                (re-find #"^[@L]\"" text)
                (read-extension (language kind) (subs text 0 2) (string-value (subs text 1) loc) loc)
                (= text "^")
                (let [token (next-token)
                      annotation (when token (form kind token))
                      validate (:metadata (language kind))
                      attrs (if validate (validate annotation loc)
                                (fail loc (str "Metadata is unavailable in " kind)))
                      [name end :as target] (next-token)
                      accepts? (:metadata-target? (language kind))
                      x (when target
                          (if accepts? (form kind target)
                            (atom-value (language kind) reserved name end)))]
                  (when-not ((or accepts? simple-symbol?) x) (fail loc "Expected a name after metadata"))
                  (with-meta x (merge (meta x) (span loc (or (meta x) end)) attrs)))
                :else (atom-value (language kind) reserved text loc)))
            ;; Read each interpolation with the current branch's ordinary form reader.
            ;; Resume literal scanning immediately after its matching parenthesis.
            (interpolate [kind text loc]
              (let [dialect (language kind)]
                (when-not (get-in dialect [:readers :interpolation])
                  (fail loc "Invalid string escape \\("))
                (loop [part text, parts []]
                  (if (str/ends-with? part "\"")
                    (read-extension dialect :interpolation (conj parts (string-value part loc))
                                    (span loc @previous))
                    (let [literal (string-value (str (subs part 0 (- (count part) 2)) "\"") loc)
                          items (group kind "(" @previous)
                          [tail end] (scan :string)]
                      (when-not (seq items) (fail loc "Expected an interpolation expression"))
                      (when-not tail (fail loc "Unclosed interpolated string"))
                      (vreset! previous end)
                      (recur (str "\"" tail)
                             (conj parts literal (if (next items) items (first items)))))))))
            (append-form [kind items [text loc :as token]]
              (let [out (if (#{"#?(" "#?@("} text)
                          (let [branch (select-branch kind text (group kind text loc) loc)]
                            (into items (comments/selected branch loc @previous)))
                          (conj items (form kind token)))]
                ;; Some readers need spans even for keywords, strings and nil.
                (if (::locations (meta items))
                  (vary-meta out update ::locations into
                             (for [i (range (count items) (count out))]
                               (or (meta (nth out i)) (span loc @previous))))
                  out)))
            (group [kind open start]
              (let [close (closing open)
                    track? (contains? (:item-locations (language kind)) open)]
                (loop [items (if track? (with-meta [] {::locations []}) []), branch-start nil]
                  (let [[text loc :as token] (next-token (= open :generic))]
                    (cond
                      (nil? token) (fail start (str "Unclosed " (if (= open :generic) "<" open) ", expected " close))
                      (= text close) (collection-value (language kind) open
                                                       (read-items (language kind) items) (span start loc))
                      (#{")" "]" "}"} text) (fail loc (str "Expected " close ", got " text))
                      :else
                      ;; Each branch value belongs to the immediately preceding output key.
                      (let [branch? (and (#{"#?(" "#?@("} open) (odd? (count items)))
                            child (if branch? (peek items) kind)
                            items (append-form child items token)]
                        (when (and branch? (not= child kind))
                          (vswap! ignored conj [branch-start (comments/end @previous)]))
                        (recur items (when-not branch? (comments/start loc)))))))))]
      (loop [forms []]
        (if-let [token (next-token)]
          (if (= output ::header) [(form output token)] (recur (append-form output forms token)))
          (let [items (read-items (language output) forms)
                active (reduce (fn [m [a b]]
                                 (apply dissoc m (map key (subseq m >= a <= b))))
                               @notes @ignored)]
            (if (seq active)
              (vary-meta items assoc ::comments/notes active ::comments/gaps @gaps)
              items)))))))
