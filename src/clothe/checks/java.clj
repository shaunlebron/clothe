(ns clothe.checks.java
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clothe.compile :as compiler]
            [clothe.reader :as reader]
            [clothe.spec :as spec]))

(def callbacks
  "(package example)
   (import :static java.lang.Math.abs)
   (defclass :abstract Base
     [:protected :final offset : int]
     (Base [n : int] (set! offset n))
     (:abstract next : int [n : int]))
   (defclass :public :final Callbacks :extends Base
     (:private Callbacks [] (super 1))
     @Override
     @(SuppressWarnings \"unused\")
     (next : int [:final n : int] (return (+ offset (abs n))))
     (:public :static main : void [args : [String]]
       (var values : [int] (java/array int 2))
       (var base : Base
         (new-proxy Base [(+ 1 2)]
           [:private :final step : int = 2]
           @Override
           (:public next : int [n : int] (return (+ offset step n)))))
       (when (not= (base.next 4) 9) (throw (new AssertionError)))
       (var listener : Runnable
         (new-proxy Runnable []
           @Override
           (:public run : void []
             (synchronized values
               (dotimes [i values.length]
                 (set! values i (call (new Callbacks) .next i)))))))
       (listener.run)
       (var table : [[int]] (java/array [int] 1))
       (set! table 0 values)
       (when (not= (get-in table [0 1]) 2) (throw (new AssertionError)))
       (var bits : long 0x80L)
       (do (>>= bits 1) :while (> bits 1))
       (try
         (case (get values 1)
           2, 3 (do (+= bits 1) (break))
           (throw (new AssertionError)))
         (catch RuntimeException e (throw (new AssertionError e)))
         (finally (+= bits 1)))
       (when (not= bits 3) (throw (new AssertionError)))))")

(defn check! [dir]
  (let [java (compiler/dialect :java)
        swift (spec/load-spec (compiler/language-file "swift.md"))
        dialects (assoc compiler/dialects :swift swift)
        emit #(compiler/compile-source java %)
        source "#?@(:java [@Deprecated (defclass A)] :swift [@MainActor (defclass B [])])"
        forms #(reader/read-forms dialects source %)
        code (emit callbacks)]
    (assert (= 1 (count (forms :java))))
    (assert (= (emit "(defclass X (f : void [] (case n [1 2] (break))))")
               (emit "#?(:java (defclass X (f : void [] (case n 1, 2 (break)))) :js (def a [1,,2]))")))
    (assert (= "@Deprecated\nclass A {}\n" (compiler/compile-forms java (forms :java))))
    (assert (= "@MainActor class B {}\n" (compiler/compile-forms swift (forms :swift))))
    (assert (str/includes? code "@Override\n  @SuppressWarnings(\"unused\")\n  int next(final int n)"))
    (assert (str/includes?
              (emit "(defclass Data [@Deprecated :private :volatile items : <Map String <List [byte]>>]
                       (accept : void [@Deprecated t : <Class ?>]))")
              "@Deprecated\n  private volatile Map<String, List<byte[]>> items;\n  void accept(@Deprecated Class<?> t)"))
    (assert (str/includes? (emit "(defclass X
                                     ;; callback
                                     @Override (run : void [] (send (char \"/\") 10_000 0.35f)))")
                           "class X {\n  @Override\n  void run() {\n    send('/', 10_000, 0.35f);"))
    (assert (= "interface Hooks {\n  void run();\n  default void reset() {}\n  static void init() {}\n  private void log() {}\n}\n"
               (emit "(definterface Hooks
                        (run : void [])
                        (:default reset : void [])
                        (:static init : void [])
                        (:private log : void []))")))
    (assert (= "abstract class Hook {\n  public abstract void run();\n  static native int read();\n  void reset() {}\n}\n"
               (emit "(defclass :abstract Hook
                        (:public :abstract run : void [])
                        (:static :native read : int [])
                        (reset : void []))")))
    (assert (= "class X {\n  Object a = new Box();\n  Object b = new Box<>(1);\n  Object c = new Box<String>();\n}\n"
               (emit "(defclass X [a : Object = (new Box)
                                   b : Object = #?(:java (new <Box> 1) :swift nil)
                                   c : Object = (new <Box String>)])")))
    (assert (str/includes? (emit "(defclass X [x : Object = #?(:java (new-proxy <Box> [1 2]))])")
                           "new Box<>(1, 2) {}"))
    (doseq [bad ["(defclass X [x : Object = (new Foo :body)])"
                 "(defclass X [x : Object = (new-proxy Foo)])"
                 "(defclass X [x : Object = (new-proxy Foo 1)])"
                 "(defclass X [x : <Box>])" "(defclass X [x : <List <Box>>])"
                 "(defclass X [x : Object = (new Box :<>)])"
                 "(definterface X (run : void [] (work)))"
                 "(definterface X (declare run : void []))"
                 "(defclass X (:native read : int [] (return 0)))"
                 "(defclass :abstract X (:abstract run : void [] (work)))"
                 "(defclass X (declare :native read : int []))"
                 "@() (defclass X)" "(defclass X [n : float = 1_f])"
                 "@Override" "@Override 2" "#[Override] (defclass X)" "(defclass X @Deprecated)"
                 "(defclass X [:public :private n : int])" "(defclass X [a b : int = 1])"
                 "(defclass X [a : int =])" "(defclass X [a : int :init 1])"
                 "(defclass X (Y []))" "(defclass X (declare f : void [] (run)))"
                 "(definterface X :implements [Y])" "(defclass X (f : void [:static a : int]))"
                 "(defclass X (f : void [] (try (run))))" "(defclass X (f : void [] (var n)))"
                 "(defclass X (f : void [] (java/for [i] (run))))"
                 "(defclass X (f : void [] (cs/inc i)))"
                 "#?(:java #[Override] :cs (defclass X))" "#?(:java (defclass X) :c @A x)"]]
      (assert (try (emit bad) false (catch clojure.lang.ExceptionInfo _ true)) bad))
    (let [out (fs/file dir "java")
          meter (fs/file out "Meter.java")
          listener (fs/file out "Callbacks.java")
          options {:shutdown p/destroy :out :string}]
      (compiler/compile! (fs/file spec/root "test/Meter.java.clo") out #{})
      (spit listener code)
      (p/shell options "javac" "-Xlint:all" "-Werror" "-d" (str out) (str meter) (str listener))
      (assert (= "4\n8\n10\n" (:out (p/shell options "java" "-cp" (str out) "example.Meter"))))
      (p/shell options "java" "-cp" (str out) "example.Callbacks"))))
