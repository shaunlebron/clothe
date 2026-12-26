(ns clothe.checks.swift
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clothe.compile :as compiler]
            [clothe.reader :as reader]
            [clothe.spec :as spec]))

;; The timing functions from Sqwift's examples/prayer.swift.
(def breathing
  "(import Foundation)
   (def inhale: TimeInterval 4)
   (def hold: TimeInterval 1)
   (def exhale: TimeInterval 6)
   (def rest: TimeInterval 1)
   (def breath (+ inhale hold exhale rest))
   (defn inCurve: Double [_ x: Double]
     (/ (- 1 (cos (* x .pi))) 2))
   (defn outCurve: Double [_ x: Double]
     (let k 3.0)
     (/ (- 1 (exp (* (- k) x))) (- 1 (exp (- k)))))
   (defn lungs: Double [:at time: TimeInterval]
     (let t (- time (* breath (floor (/ time breath)))))
     (when (< t inhale) (return (inCurve (/ t inhale))))
     (when (< t (+ inhale hold)) (return 1))
     (when (< t (+ inhale hold exhale)) (return (- 1 (outCurve (/ (- t inhale hold) exhale)))))
     0)")

(def values
  "(deftypealias Words (:first String, :last String))
   (defn countSteps: Int []
     (var n: Int 0)
     (repeat (set! n (+ n 1)) :while (< n 3))
     n)
   (def names: [Words] ['(\"one\" \"two\") (:first \"three\", :last \"four\")])
   @discardableResult
   (defn greeting: String [_ key: String]
     (let table: {String Words} {\"pair\" (get names 0)})
     (let (a, b) (get-in table [key ! .self]))
     (+ a b))
   (defn optional: Int [_ maybe: \"(Int, Int)?\"]
     (if [:let [(tuple a b) maybe]] (+ a b) 0))
   (defn length: Int [_ text: String?]
     (let upper (call text ?.uppercased))
     (?? (get upper ?.count) 0))
   (defn mutate [_ x: (inout Int)] (set! x (+ x 1)))
   (defn register [_ handler: @escaping @Sendable (fn: Void [(inout Int) :async :throws])])
   (defn change: Int []
     (let start 1)
     (var x start)
     (var y: Int 2)
     (set! x (+ x y))
     (set! y 4)
     (+ x y))")

(def declarations
  "(defprotocol Named
     (swift/prop name: String :get)
     (describe: String []))
   (defclass Base []
     (describe: String [] \"base\"))
   (defclass Child: Base Named [name: String]
     (init [name: String] (set! self.name name))
     (:override describe: String [] self.name))
   (extension Cross (doubledWidth: CGFloat [] (* width 2)))
   (defenum Reply [:case empty :case missing :case (message. :code Int :text String)])
   (def reply: Reply (message. :code 200 :text \"OK\"))
   (defenum Line: String CaseIterable [:case off = \"Off\", :case text = \"Text\"])
   (defn answer: Int [] 42)
   (defn answer: String [_ text: String] text)
   (def numbers [1 2 3])
   (def twice (numbers.map #(* % 2)))
   (def sorted (numbers.sorted :by #(> %1 %2)))
   (def addOne (fn: Int [x: Int] (+ x 1)))
   (def upper (call [\"a\" \"b\"] .map (fn [s] (s.uppercased))))")

(def queries
  "(defn extract: String [_ item: Any]
     (when [:case text: String item :when (not text.isEmpty)] (return text))
     \"missing\")
   (defn parse: Int [_ maybe: String?]
     (guard :let maybe [n (Int maybe)] :when (> n 0) :else (return 0))
     n)
   (defn countOK: Int [_ replies: [Reply]]
     (var total 0)
     (doseq [:case (message. :code c :text text) replies :when (= c 200)]
       (set! total (+ total text.count)))
     total)
   (defn code: Int [_ r: Reply]
     (match r (message. c _) (return c) .empty, .missing (return 0)))
   (defn classify: String [_ n: Int]
     (case n 0 (return \"zero\") 1, 2 (return \"small\") (return \"other\")))
   (defn countdown: Int [_ n: Int]
     (var remaining n)
     (while [(> remaining 0) :when true] (set! remaining (- remaining 1)))
     remaining)
   (defn invoke: Int [_ key: String]
     (let handlers: \"[String: (Int) -> Int]\" {\"increment\" addOne})
     (?? (call-in handlers [key ?] 4) -1))
   (defn firstValue: Int [_ values: [Int]]
     (cond [:let [x values.first] :when (> x 1)] (return x)
           values.isEmpty (return 0)
           :else (return 1)))")

(defn compile-and-run! [dir id code]
  (let [source (fs/file dir (str id ".swift"))
        exe (fs/file dir id)]
    (spit source code)
    (p/shell {:shutdown p/destroy} "swiftc" "-warnings-as-errors" "-module-cache-path"
             (str (fs/path dir "cache")) (str source) "-o" (str exe))
    (p/shell {:shutdown p/destroy} (str exe))))

(defn module-code [source]
  (:code (first (compiler/compile-module (compiler/read-module source) "example.swift.clo" {}))))

(defn check! [dir]
  (let [path (compiler/language-file "swift.md")
        swift (compiler/load-language "swift")
        cross (some (fn [{:keys [role text]}]
                      (when (and (= role "input") (re-find #"\(defstruct Cross[: ]" text)) text))
                    (spec/blocks path))]
    (assert cross)
    (let [emit #(compiler/compile-source swift %)
          source "@(available iOS 17.0 *) @discardableResult (defn ready: Bool [] true)"
          [form] (reader/read-forms {:swift swift} source :swift)]
      (assert (= 'defn (first form)))
      (assert (= 2 (count (:clothe.swift/attributes (meta form)))))
      (assert (str/starts-with? (emit source) "@available(iOS 17.0, *) @discardableResult func ready() -> Bool"))
      (assert (= (emit "(defclass View [] @objc (:override draw [_ r: NSRect]))")
                 (emit "(defclass View [] (@objc :override draw [_ r: NSRect]))")))
      (assert (str/includes? (emit "(defn f [_ cb: @(convention c) (fn: Void [Int32])])")
                             "@convention(c) (Int32) -> Void"))
      (assert (str/includes? (emit "(defstruct X [@State :private :var n: Int = 0])")
                             "@State private var n: Int = 0"))
      (assert (= "struct Settings {\n  static let n: Int = limit\n  var enabled: Bool = false\n}\n"
                 (emit "(defstruct Settings [:static n: Int = limit, :var enabled: Bool = false])")))
      (assert (= "let f = { () -> Bool in return (1 == 1) }\n"
                 (emit "(def f (fn: Bool [] (= 1 1)))")))
      (assert (= "let notify = { [unowned self, title] in self.update(title) }\n"
                 (emit "(def notify (fn :captures [[:unowned self] title] [] (self.update title)))")))
      (assert (= "let add = { [bias] (n: Int) -> Int in return (n + bias) }\n"
                 (emit "(def add (fn: Int :captures [bias] [n: Int] (+ n bias)))")))
      (assert (str/includes? (emit "(defn f [:var x: (inout Int)])") "func f(var x: inout Int)"))
      (assert (= "let point = (x: f(a, b), y: g())\n"
                 (emit "(def point (:x (f a, b), :y (g)))")))
      (assert (= "switch r {\ncase .a(let x), .b(let x): print(x)\ndefault: break\n}\n"
                 (emit "#?(:swift (match r (a. x), (b. x) (print x) (break)) :py (f, x))")))
      (assert (str/includes? (emit "(defstruct X [a: [Int]] (swift/prop x: Int (get (get a 0))))")
                             "return a[0]"))
      (doseq [level ["private" "fileprivate" "internal" "package" "public"]]
        (let [declaration (str "(defclass X [:(" level " set) :var n: Int])")]
          (assert (str/includes? (emit declaration) (str level "(set) var n: Int")))
          (assert (= (emit declaration) (emit (str/replace declaration ":(" ": ("))))))
      (assert (str/includes? (emit "(defclass X [@State :(private set) :var n: Int = 0])")
                             "@State private(set) var n: Int = 0"))
      (assert (str/includes? (emit "(defclass X [:(unowned unsafe) owner: X])")
                             "unowned(unsafe) let owner: X"))
      (assert (str/includes? (emit "(defclass X [:(nonisolated unsafe) :var n: Int])")
                             "nonisolated(unsafe) var n: Int"))
      (assert (str/includes? (emit "(defclass X [handler:(fn: Void [Int]), point : (Int, Int)])")
                             "let handler: (Int) -> Void\n  let point: (Int, Int)"))
      (assert (= "let result = draw((x, y), color)\n"
                 (emit "(def result (draw (x, y), color))")))
      (assert (= "typealias Pair = (Int, (x: Int, y: Int))\n"
                 (emit "(deftypealias Pair (Int, (:x Int, :y Int)))")
                 (emit "(deftypealias Pair (tuple Int (tuple :x Int :y Int)))"))))
    (let [languages (assoc compiler/dialects :swift swift)
          read-as #(reader/read-forms languages %1 %2)
          tuples "#?(:py (f, x) :swift (f, x) :js (f, x))"
          source "#?(:c ##(when (defined FLAG) (draw)) :swift ##(when DEBUG (run #(+ % 1))))"]
      (let [choice "#?(:swift (defclass X [:(private set) :var n: Int]) :py (def x (get a #[:(inc i)])))"]
        (assert (= (read-as choice :py) (read-as "(def x (get a #[:(inc i)]))" :py)))
        (assert (str/includes? (compiler/compile-source swift choice) "private(set) var n: Int")))
      (doseq [kind [:py :swift]]
        (assert (= '[(tuple f x)] (read-as tuples kind)) kind))
      (assert (= '[(f x)] (read-as tuples :js)))
      (assert (= 'pp/when (ffirst (read-as source :c))))
      (assert (= "let label = \"\\(now()) \\(String(\"\\(n)\"))\"\n"
                 (compiler/compile-source swift "(def label \"\\((now)) \\(String \"\\(n)\")\")")))
      (assert (= "let x = (a !== b)\n"
                 (compiler/compile-source swift "(def x #?(:swift (!== a b) :c (not= a b)))")))
      (assert (= 'swift/short (-> (read-as source :swift) first last last first)))
      (assert (= (compiler/compile-source swift "(def text \"x \\(n)\")")
                 (compiler/compile-source swift "#?(:swift (def text \"x \\(n)\") :c (print 1))")))
      (doseq [source ["#?(:swift (print 1) :c \"\\(x)\")" "#?(:swift (print 1) :c #(draw))"
                      "#?(:c (draw) :swift ##(include \"a.h\"))" "#?(:swift (print 1) :c :=)"]]
        (assert (try (read-as source :swift) false (catch clojure.lang.ExceptionInfo _ true)) source)))
    (doseq [invalid ["(defn f [x: Int =])" "(defn f [x y: Int = 1])"
                     "(def p (1,))" "(def p (:x 1,))" "(def p (x,, y))"
                     "(case n 1, 2)" "(match n .a,, .b (run))"
                     "(defstruct X [n: Int 1])" "(defstruct X [n: Int =])"
                     "(defstruct X [x y: Int = 1])" "(defenum X: Int [:case a 1])"
                     "(defenum X: Int [:case a =])" "(defn f [x :- Int := 2 :-> Int] x)"
                     "(defn f [x: Int -> Bool] true)" "(defn f [] ->)"
                     "(def f (fn [-> Bool] true))" "(def f (fn: Bool []))"
                     "(deftypealias Bad (fn [Int -> Bool]))" "(deftypealias Bad (fn [Int] -> Bool))"
                     "(def f (fn [x: Int] -> Bool true))" "(def f (fn :block [] true))"
                     "(defprotocol P (f: Bool [] true))" "(defprotocol P (f [] -> Bool))"
                     "(defn f [] -> Bool true)" "(defclass X [] (f [] -> Bool true))"
                     "(defn f ([] 0) ([x: Int] x))" "(defn f ([] -> Int 0))"
                     "(def f (fn [x: Int = 1] x))" "(defprotocol P (f [x: Int = 1]))"
                     "(def a (.read x))" "(def a (-> x .read))" "(def a (-> x (.take 2)))"
                     "(=== a)" "(!== a b c)" "(is x)" "(is x [Int Int])"
                     "\"\\()\"" "\"\\(a\"" "\"\\(a)" "(swift/interpolate x)" "(pp/if X a b)"
                     "##(when DEBUG)" "##(if DEBUG (draw))" "##(when (defined X) (draw))"
                     "##(if DEBUG (do) (draw))" "##(include \"a.h\")"
                     "(defn f [] (let [:var x 1] (print x)))"
                     "(defn f [] (let :var x 1))"
                     "(deftypealias Pair (Int Int))" "(defn f [x: (:a Int :b Int)])"
                     "(defn f: [(Int Int)] [] 1)" "@objc" "@(bad)"
                     "(defn f [x: [(inout Int)]])" "(defn f [x: (consuming (borrowing Int))])"
                     "(defn f [x: @autoclosure (fn: Int [Int])])"
                     "(deftypealias Bad @escaping (fn: Int [Int]))"
                     "(defn bad [x: @escaping Int])"
                     "(def f (fn [:name x: Int] x))" "(def a (call-in f [?]))"
                     "(def f #(+ % #(* % 2)))" "(def f #(print %&))"
                     "(def f ^{:captures [[:weak self]]} (fn [] (run)))"
                     "(def f (fn :captures self [] (run)))"
                     "(def f (fn :captures [] [] (run)))"
                     "(def f (fn :captures [[:weak]] [] (run)))"
                     "(def f (fn :captures [[:strong self]] [] (run)))"
                     "(def f (fn :captures [[:weak self]] (run)))"
                     "(defenum Bad [:case invalid :other x])" "(defclass A [] (init [] -> Int 1))"
                     "(defn f [] (guard [ready] :else (return)))"
                     "(defn f [] (guard :let x))" "(defn f [] (when [:let :when ok] (print)))"
                     "(defn f [] (when [:case ^:var x y] (print)))"
                     "(defn f [] (doseq [:case x xs :when a b] (print)))"
                     "(defn f [] (when [:case p x y] (print)))"
                     "(def a '(x 1))" "(def a [1 :label])" "(def a: [A B] [])"
                     "(def x (get-in t [key ?]))" "(defn f [] (let [a] (print a)))"
                     "(defstruct X [a :])" "(defstruct X: [])"
                     "(defstruct X [] (swift/prop x: Int))"
                     "(defstruct X [] (swift/prop x: Int (get)))"
                     "(defstruct X [] (swift/prop x: Int (set (print newValue))))"
                     "(defstruct X [] (swift/prop x: Int (get 1) (get 2)))"
                     "(defstruct X [] (swift/prop x: Int (get 1) (didSet (print x))))"
                     "(defstruct X [] (swift/prop x: Int = 0 (get 1)))"
                     "(defstruct X [] (swift/prop x: Int = 0 (didSet [a b] (print a))))"
                     "(defprotocol X (swift/prop x: Int (get 1)))"
                     "(defclass X [:private-set :var n: Int])"
                     "(defclass X [:(private get) :var n: Int])"
                     "(defclass X [:(private set extra) :var n: Int])"
                     "(defclass X [:(public set) :(private set) :var n: Int])"
                     "(defclass X [] (:(private set) read [] 1))"
                     "(defclass X [:weak parent: X?])" "(defclass X [:(private set) count: Int = 0])"
                     "(defn f [x: Int ->] x)" "(defn f [:by x] x)"
                     "(defn f [] (draw :at))" "(defstruct X [^:static x: Int])"]]
      (assert (try (compiler/compile-source swift invalid) false
                   (catch clojure.lang.ExceptionInfo _ true)) invalid))
    (doseq [options ["{:outputs [:java] :swift {:auto-arg-labels? false}}"
                     "{:outputs [:swift] :swift {:auto-arg-labels? _}}"
                     "{:outputs [:swift] :swift {:other _}}"
                     "{:outputs [:swift] :swift _}"]]
      (assert (try (compiler/read-module (str "(ns example " options ") (defclass X [])")) false
                   (catch clojure.lang.ExceptionInfo _ true)) options))
    (doseq [opts ["" " :opts {:swift {:auto-arg-labels? true}}"]]
      (assert (str/includes? (module-code (str "#clothe {:langs [:swift]" opts "} (defn f [x: int])"))
                             "func f(x: Int)")))
    (compile-and-run! dir "labels"
      (module-code
        "#clothe {:langs [:swift] :opts {:swift {:auto-arg-labels? false}}}
         (defprotocol Scaler (scale: Int [x: Int, :by factor: Int]))
         (defclass Offset: Scaler [base: Int]
           (init [value: Int = 1] (set! self.base value))
           (scale: Int [x: Int, :by factor: Int] (* (+ base x) factor)))
         (defn sum: Int [x y: Int, _ z: Int, :extra extra: Int] (+ (+ x y) (+ z extra)))
         (def add (fn [x: Int] (sum x 1 2 :extra 3)))
         (def offset (Offset 2))
         (precondition (= (offset.scale (add 1) :by 2) 18))"))
    (compile-and-run! dir "properties"
      (str (compiler/compile-source swift
             "(defprotocol Sized (swift/prop size: Int :get :set))
              (defclass Gauge: Sized
                [:weak :var parent: Gauge?,
                 :(private set) :var changes: Int = 0,
                 :var previous: Int = 0,
                 :var pending: Int = 0,
                 :var callback: (fn: Void [Int]) = (fn [_] (return))]
                (swift/prop value: Int = 0
                  (willSet [incoming] (set! pending incoming))
                  (didSet
                    (set! previous oldValue)
                    (set! changes (+ changes 1))))
                (swift/prop size: Int
                  (get
                    (let values [value])
                    (get values 0))
                  (set [amount]
                    (set! value amount)
                    (callback amount)))
                (swift/prop onChange: (fn: Void [Int]) = (fn [_] (return))
                  (didSet (set! callback onChange))))")
           "let gauge = Gauge()
            var owner: Gauge? = Gauge()
            gauge.parent = owner
            owner = nil
            precondition(gauge.parent == nil)
            var last = 0
            gauge.onChange = { last = $0 }
            gauge.size = 3
            gauge.size = 9
            precondition(gauge.size == 9 && last == 9 && gauge.changes == 2)
            precondition(gauge.previous == 3 && gauge.pending == 9)"))
    (compile-and-run! dir "cross"
          (str (compiler/compile-source swift breathing)
               (compiler/compile-source swift values)
               (compiler/compile-source swift
                 (str cross "\n"
                      "(defstruct Counter [:var value: Int])
                       (defn scaled: CGFloat [_ h: CGFloat :by factor: CGFloat]
                         (let c: Cross (Cross.at :height h))
                         (c.scaledWidth :by factor))"))
               (compiler/compile-source swift declarations)
               (compiler/compile-source swift queries)
               (compiler/compile-source swift
                 "(defclass Box []
                    (watch: (fn: Bool []) []
                      (fn :captures [[:weak self]] [] (not= self nil)))
                    ##(when (not false)
                        (text: String [:for n: Int = (+ 1 2), enabled: Bool = false]
                          ##(if true
                              \"n=\\(n), next=\\(+ n 1), \\(enabled), \\(String \"ok\"), \\\\(literal)\"
                              \"other\"))))
                  (defn checkBox: Bool [_ a: Box, _ b: Box, _ x: Any]
                    (var valid false)
                    ##(when (and true (not false))
                        (set! valid (and (=== a a) (!== a b) (is x [Int]))))
                    valid)
                  ##(if false
                      (def sample 0)
                      (do (def sample 1) (def box (Box))))")
               "precondition(countSteps() == 3)
                var watched: Box? = Box()
                let alive = watched!.watch()
                precondition(alive())
                watched = nil
                precondition(!alive())
                precondition(sample == 1 && checkBox(box, Box(), [1]))
                precondition(box.text() == \"n=3, next=4, false, ok, \\\\(literal)\")
                precondition(box.text(for: 7, enabled: true).hasPrefix(\"n=7, next=8, true\"))
                precondition(length(\"abc\") == 3 && length(nil) == 0)
                precondition(optional((2, 3)) == 5 && optional(nil) == 0)
                precondition(extract(\"ok\") == \"ok\" && extract(1) == \"missing\")
                precondition(parse(\"3\") == 3 && parse(nil) == 0 && parse(\"-1\") == 0)
                precondition(countOK([reply, .empty, reply]) == 4)
                precondition(code(reply) == 200 && code(.empty) == 0 && code(.missing) == 0)
                precondition(classify(1) == \"small\" && classify(2) == \"small\")
                precondition(classify(0) == \"zero\" && countdown(4) == 0)
                precondition(invoke(\"increment\") == 5 && invoke(\"missing\") == -1)
                precondition(firstValue([]) == 0 && firstValue([9]) == 9)
                precondition(Child(name: \"test\").describe() == \"test\")
                precondition(Cross.at(height: 8).doubledWidth() == 8)
                precondition(Line.allCases.count == 2 && Line.off.rawValue == \"Off\")
                precondition(answer() == 42 && answer(\"ok\") == \"ok\")
                precondition(twice == [2, 4, 6] && sorted == [3, 2, 1] && addOne(3) == 4)
                precondition(upper == [\"A\", \"B\"])
                precondition(lungs(at: -1) == 0 && lungs(at: 12) == 0)
                precondition(abs(lungs(at: 2) - 0.5) < 1e-12)
                precondition(lungs(at: 4) == 1 && lungs(at: 5) == 1 && lungs(at: 11) == 0)
                precondition(change() == 7 && greeting(\"pair\") == \"onetwo\")
                precondition(scaled(8, by: 3) == 12)
                var counter = Counter(value: 0)
                counter.value = 1
                precondition(counter.value == 1)"))
    (when (= "Mac OS X" (System/getProperty "os.name"))
      (compile-and-run! dir "prayer"
        (compiler/compile-source swift (slurp (fs/file spec/root "test/prayer.swift.clo"))))
      (let [source (fs/file dir "touches.swift")]
        (spit source (compiler/compile-source swift (slurp (fs/file spec/root "test/touches.swift.clo"))))
        (p/shell {:shutdown p/destroy} "swiftc" "-warnings-as-errors" "-module-cache-path"
                 (str (fs/path dir "cache")) "-typecheck" (str source))))
    (println "Verified Swift fragments and native Swift execution")))
