(require '[babashka.process :as p]
         '[babashka.fs :as fs]
         '[clojure.string :as str])
(def here (fs/parent (fs/canonicalize *file*)))
(defn file [name] (fs/file here name))
(load-file (str (file "../launcher/common.clj")))
(load-file (str (file "generate.clj")))
(require '[launcher.common :refer [path run]]
         '[cjc.compiler :as compiler])

(defn common [name] (slurp (path "src/_common" name)))
(defn replace! [source before after]
  (assert (str/includes? source before) (str "Missing reference: " before))
  (str/replace source before after))

(defn module-tests [dir]
  (let [source (fs/file dir "camera.cjc")
        out (fs/path dir "generated")
        compile-file #(p/shell {:continue true :shutdown p/destroy :out :string :err :string}
                               "bb" (str (file "compile.clj")) (str %) (str out))
        invoke #(compile-file source)
        function "(defn half-angle [x :- double, :-> double] (* x 0.5))"
        module (str "(ns flex.camera {:outputs [:c-header :c :cpp :objc :objcpp :glsl]})\n" function)]
    (doseq [bad [""
                 "(ns flex.camera {:outputs []})"
                 "(ns flex.camera {:outputs [:c :c]})"
                 "(ns flex.camera {:outputs [:unknown]})"
                 "(ns flex.camera {:outputs [:c :glsl]}) (defn f [x :- int, :-> int] x)"
                 "(ns flex.camera {:outputs [:c]})"
                 "(ns flex.camera.c {:outputs [:c :glsl]})"]]
      (spit source (str bad "\n" function))
      (assert (not (zero? (:exit (invoke)))))
      (assert (not (fs/exists? out))))
    (let [single (fs/file dir "camera.c.cjc")]
      (doseq [bad ["(ns flex.camera {:outputs [:c]})"
                   "(ns flex.camera.c {:outputs [:c] :fn-prefix \"bad\"})"
                   "(ns flex.camera.c {:outputs [:c]}) (static x :- int) (static x :- float)"
                   "(ns flex.camera.c {:outputs [:c]}) (static x :- int) (defn g [x :- int, :-> int] x)"
                   "(ns flex.camera.c {:outputs [:c]}) (static a :- (array int 2)) (defn g [:-> void] (set! a a))"
                   "(ns flex.camera.c {:outputs [:c]}) (static x :- int) (defn g [:-> void] (set! x 2.0))"
                   "(ns flex.camera.cpp {:outputs [:c]})"
                   "(ns flex.camera.cpp {:outputs [:cpp]})"
                   "(ns flex.camera {:outputs [:c :glsl]})"
                   "(ns flex.camera.c {:outputs [:c]}) (defn f [x :- double, :-> vec2] (vec2 x x))"]]
        (spit single (str bad "\n" function))
        (assert (not (zero? (:exit (compile-file single)))))
        (assert (not (fs/exists? out)))))
    (spit source module)
    (fs/create-dirs out)
    (let [existing (fs/file out "camera.glsl")]
      (spit existing "// handwritten")
      (assert (str/includes? (:err (invoke)) "Refusing to replace"))
      (assert (= "// handwritten" (slurp existing)))
      (assert (not (fs/exists? (fs/path out "camera.h"))))
      (fs/delete existing))
    (let [result (invoke)] (assert (zero? (:exit result)) (:err result)))
    (let [header (fs/file out "camera.h")
          current (slurp header)]
      (spit header (replace! current "tools/cjc/compile.clj" "tools/projection/compile.clj"))
      (assert (zero? (:exit (invoke))))
      (assert (= current (slurp header))))
    ;; Each single-output module must find the identical file already generated above.
    (doseq [[kind [_ suffix]] compiler/formats]
      (let [single (fs/file dir (str "camera" suffix ".cjc"))]
        (spit single (str "(ns flex.camera" suffix " {:outputs [" kind "]})\n" function))
        (let [result (compile-file single)]
          (assert (and (zero? (:exit result)) (empty? (:out result))) (str result)))))
    (doseq [ext ["c" "cpp" "m" "mm"]]
      (run {} "clang" "-Wall" "-Werror" "-c" (str (fs/path out (str "camera." ext)))
           "-o" (str (fs/path out (str ext ".o")))))
    (let [client (fs/file dir "client.c")]
      (spit client "#include \"generated/camera.h\"\nint main(void) {return half_angle(6.0) != 3.0;}\n")
      (run {} "cc" (str client) "-o" (str (fs/path dir "client")))
      (run {} (str (fs/path dir "client"))))
    (assert (str/includes? (slurp (fs/file out "camera.glsl")) "float half_angle(float x)"))
    (let [result (invoke)]
      (assert (and (zero? (:exit result)) (empty? (:out result)))))
    (println "Verified module output selection, native compilation and unchanged rebuilds")))

(defn native-block-tests [dir]
  (let [src (fs/file dir "blocks.h.cjc")
        out (fs/path dir "blocks")
        header (fs/file out "blocks.h")
        module "(ns flex.blocks.h {:outputs [:c-header]})\n"
        invoke (fn [& flags]
                 (apply p/shell {:continue true :shutdown p/destroy :out :string :err :string}
                        "bb" (str (file "compile.clj")) (concat flags [(str src) (str out)])))]
    (spit src (str module "(defn f [size :- int, :-> int]\n  (set! size 42)\n  size)"))
    (let [{:keys [exit err]} (invoke)]
      (assert (and (pos? exit) (str/includes? err "blocks.h.cjc:3:9:")
                   (str/includes? err "immutable binding")
                   (str/includes? err "(set! size 42)\n        ^")
                   (not (fs/exists? header))) err))
    (spit src (str module
                   "(defn count-up [limit :- int, :-> int]
                      (var i 0)
                      (var seen 0)
                      (while (< i limit)
                        (set! i (+ i 1))
                        (when (< i 2) (continue))
                        (let [step :- int, 1] (set! seen (+ seen step)))
                        (when (< 4 seen) (break)))
                      (min seen limit))
                    (defn active-frame [n :- unsigned, :-> bool]
                      (and (>= n 12) (<= n 20) (not= n 16)))
                    (defn choose [n :- int, :-> int]
                      (var value 0)
                      (case n
                        0 (set! value 1)
                        1 (do (local x 2) (set! value x))
                        (set! value 3))
                      value)
                    (defn grid [:-> int]
                      (var total :- int 0)
                      (dotimes [i 2 j 3 k 4]
                        (when (< k 1) (continue))
                        (when (> k 2) (break))
                        (set! total (+ total 1))
                        (set! total (+ total k)))
                      total)
                    (defn twice [n :- int, :-> int]
                      (loop [x 1] (let [next-x :- int, (* 2 x)] (if (< x n) (recur next-x) x))))"))
    (assert (pos? (:exit (invoke "--check"))))
    (assert (not (fs/exists? out)))
    (let [result (invoke "--debug")]
      (assert (zero? (:exit result)) (:err result)))
    (assert (str/includes? (slurp header) (str "#line 5 \"" src "\"")))
    (let [line (inc (count (take-while #(not (str/includes? % "dotimes")) (str/split-lines (slurp src)))))]
      (assert (= 3 (count (filter #(= % (str "#line " line " \"" src "\""))
                                  (str/split-lines (slurp header)))))))
    (assert (zero? (:exit (invoke "--debug" "--check"))))
    (let [original (slurp src)
          snapshot (slurp header)
          mtime (fs/last-modified-time header)]
      (assert (zero? (:exit (invoke "--debug"))))
      (assert (= mtime (fs/last-modified-time header)))
      (spit src (replace! original "step :- int, 1" "step :- int, 2"))
      (let [{:keys [exit err]} (invoke "--check" "--debug")]
        (assert (and (pos? exit) (str/includes? err "Stale") (= snapshot (slurp header))) err))
      (spit src original))
    (let [client (fs/file dir "blocks.c")]
      (spit client "#include \"blocks/blocks.h\"\nint main(void) {
          if (!active_frame(12) || active_frame(16) || active_frame(21)) return 1;
          return choose(0) != 1 || choose(1) != 2 || choose(2) != 3 || grid() != 30 || count_up(0) != 0 || count_up(3) != 2 || count_up(8) != 5 || twice(5) != 8;
        }")
      (doseq [lang ["c" "c++"]]
        (let [exe (str (fs/path dir (str "check-" lang)))]
          (run {} "clang" "-x" lang "-Wall" "-Werror" "-g" (str client) "-o" exe)
          (run {} exe))))))

(defn member-tests [dir]
  (let [source (fs/file dir "fields.h.cjc")
        client (fs/file dir "fields.c")
        compile-body
        (fn [body]
          (spit source (str "(ns fields.h {:outputs [:c-header]})\n"
                            "(defn update-sample [p :- (* sample), :-> int]\n" body ")"))
          (let [module (compiler/read-module (slurp source))
                options {:standalone true :debug-file source}
                code (:code (first (compiler/compile-module module source options)))]
            (spit client (str "struct sample { struct { int last_ms; } pos; const int fixed; struct { int x; } points[2]; };\n"
                              "extern const int host_table[2][2], fixed_global;\n"
                              "extern int known(int); extern int (*handlers[])(int);\n"
                              "static int calls, indices;\n"
                              "int next_index(void) { ++indices; return 1; }\n"
                              "struct sample *fetch(struct sample *p) { ++calls; return p; }\n"
                              code "\nint main(void) { struct sample p = {{3}, 0, {{0},{0}}};"
                              " return update_sample(&p) != 4 || calls != 1 || indices != 1 || p.pos.last_ms != 4 || p.points[1].x != 4; }"))))]
    ;; The explicit selector forms must emit the same code as direct access.
    (compile-body "(local old :- int (get p->pos .last-ms))
                   (set! p->pos .last-ms (+ old 1))
                   (set-in! (fetch p) [->points (next-index) .x] p->pos.last-ms)
                   (get-in p [->points 1 .x])")
    (let [explicit (slurp client)]
      (compile-body "(local old :- int p->pos.last-ms)
                     (set! p->pos.last-ms (+ old 1))
                     (set-in! (fetch p) [->points (next-index) .x] p->pos.last-ms)
                     (get-in p->points [1 .x])")
      (assert (= explicit (slurp client))))
    (doseq [lang ["c" "c++"]]
      (let [exe (str (fs/path dir "members"))]
        (run {} "clang" "-x" lang "-Wall" "-Werror" (str client) "-o" exe)
        (run {} exe)))
    ;; Native names, including references outside a block, are resolved by Clang.
    (doseq [bad ["missing" "(set! missing 1)\n0" "(set! fixed-global 1)\n0"
                 "(missing.update 1)" "(call handlers 0 missing)" "(known bad-argument)"
                 "(dotimes [i 1 j 2] (break)) j"
                 "(dotimes [i 1] (var sampled :- int 0)) sampled"
                 "(dotimes [i 2] (continue)) i"
                 "(if (< 1 2) (local i :- int 1) (local i :- int 2)) i"
                 "(while (< 0 1) (var i :- int 0) (break)) i"
                 "p->missing" "p.pos.last-ms" "(misspelled p)" "(fetch p p)" "(set! p->fixed 1)\n0"
                 "(get missing-table 0)" "(get-in host-table [0 1 2])"
                 "(set-in! host-table [0 1] 2)\n0"]]
      (compile-body bad)
      (doseq [lang ["c" "c++"]]
        (let [{:keys [exit err]} (p/shell {:continue true :err :string :shutdown p/destroy}
                                         "clang" "-x" lang "-fsyntax-only" (str client))]
          (assert (and (pos? exit) (str/includes? err "fields.h.cjc:3:")) err))))))

(defn native-call-tests [dir]
  (let [source (fs/file dir "calls.h.cjc")
        client (fs/file dir "calls.c")
        header (fs/file dir "native.h")
        exe (str (fs/path dir "calls"))]
    (spit header "#define OFFSET 2
static int count;
static const unsigned short sample_table[1][2] = {{0, 2}};
static int results[1];
static int next_value(void) { return ++count; }
static int active(void) { return count == 1; }
static void increment(int x) { count += x; }
static int current(void) { return count; }
struct callbacks { void (*update)(int); int (*read_count)(void); };
struct options { struct callbacks *hooks; void (*complete)(int); };
static struct callbacks items[] = {{increment, current}};
static struct callbacks *host_hooks = items;
static void (*handlers[])(int) = {increment};
static int receivers, indices, arguments;
static struct callbacks *fetch(void) { ++receivers; return items; }
static int next_index(void) { ++indices; return 0; }
static int argument(void) { ++arguments; return 16; }")
    (spit source "(ns calls.h {:outputs [:c-header]})
#(include \"native.h\")
(defn update-camera [i :- int, :-> void] (increment i))
(defn shadow [count :- int, :-> int] count)
(defn globals [:-> int]
  (set! count 1)
  (host-hooks->update count)
  (call handlers 0 count)
  (+ (shadow 3) count))
(defn run-test [:-> int]
  (local distance :- float (sqrtf 9f))
  (local first :- int (next-value))
  (when (and (active) (= first 1)) (update-camera (+ first OFFSET)))
  (increment (int distance))
  (set! results 0 (get-in sample-table [0 1]))
  (+ (current) (get results 0)))
(defn callbacks [options :- (struct options), cam :- (* callbacks), :-> int]
  (options.complete 1)
  (cam->update 2)
  (call handlers (next-index) 4)
  (call-in items [0 .update] 8)
  (call-in (fetch) [(next-index) .update] (argument))
  (call (fetch) ->update 32)
  (local before :- int (options.hooks->read-count))
  (+ before (call-in items [0 .read-count]) (call (fetch) ->read-count)))")
    (run {} "bb" (str (file "compile.clj")) (str source) dir)
    (spit client "#include \"calls.h\"
int main(void) {
  struct options options = {items, increment};
  if (run_test() != 9) return 1;
  if (globals() != 7 || count != 4) return 3;
  count = 0;
  if (callbacks(options, items) != 3 * 63) return 2;
  return receivers != 3 || indices != 2 || arguments != 1;
}")
    (doseq [lang ["c" "c++" "objective-c" "objective-c++"]]
      (run {} "clang" "-x" lang "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe))
    (let [forms (compiler/read-forms
                  "(defn limit [value :- int, :-> int] (std/clamp value 2 64))
                   (defn apply-limit [state :- (& Status), :-> void]
                     (var value :- (typedef Sample))
                     (sample-api/set-value (limit value.count))
                     (set! state.result (sample-api/result)))
                   (defn write-first [rows :- (& Rows), :-> void]
                     (local row :- (& Row) (get rows 0))
                     (set! row.count 7))
                   (defn read-first [rows :- (& (const Rows)), :-> int]
                     (get-in rows [0 .count]))
                   (defn add-values [rows :- (& (const Rows)), :-> int]
                     (var sum 0)
                     (doseq [row :- (& (const Row)), rows
                             value :- int, (row.items)]
                       (when (= value 0) (continue))
                       (set! sum (+ sum value)))
                     sum)
                   (defn result [:-> int]
                     (var state :- (typedef Status))
                     (apply-limit state)
                     state.result)")]
      (spit client (str "#include <algorithm>
#include <array>
namespace sample_api {
  int v;
  void set_value(int i) { v=i; }
  int result() { return v; }
}
struct Status { int result; };
struct Sample { int count = 65; };
static int calls;
struct Row {
  int count = 0;
  std::array<int,3> items() const { ++calls; return {1,0,2}; }
};
using Rows = std::array<Row,2>;
"
                        (compiler/emit :c forms {})
                        "int main() {
  Rows rows{};
  write_first(rows);
  return read_first(rows) != 7 || result() != 64 || add_values(Rows{}) != 6 || calls != 2;
}"))
      (run {} "clang++" "-x" "c++" "-std=c++17" "-Wall" "-Werror" (str client) "-o" exe)
      (run {} exe)
      (assert (try (compiler/emit :c forms {:shared? true}) false
                   (catch clojure.lang.ExceptionInfo _ true))))
    (let [forms (compiler/read-forms
                  "(defn ^:export render [encoder :- id, :-> int]
                     (objc/send encoder :bind (objc/send encoder :source) :atIndex 2)
                     (objc/send encoder :count))")
          code (compiler/emit :c forms {})]
      (assert (str/includes? code "[encoder bind:[encoder source] atIndex:2]"))
      (spit client (str "@interface Encoder
- (id)source;
- (void)bind:(id)source atIndex:(int)index;
- (int)count;
@end\n" code))
      (doseq [lang ["objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-fsyntax-only" "-Wall" "-Werror" (str client)))
      (assert (try (compiler/emit :c forms {:shared? true}) false
                   (catch clojure.lang.ExceptionInfo _ true))))
    ;; math.h owns the signatures of direct native calls.
    (doseq [bad ["(fabsf 1f 2f)" "(fminf 1f)" "(atan2 1f)" "(call handlers 0 1 2)"]]
      (let [forms (compiler/read-forms (str "(defn f [:-> float] " bad ")"))
            code (compiler/emit :c forms {})]
        (spit client (str "#include <math.h>\n#include \"native.h\"\n" code))
        (let [{:keys [exit err]} (p/shell {:continue true :err :string :shutdown p/destroy}
                                         "clang" "-fsyntax-only" (str client))]
          (assert (and (pos? exit) (str/includes? err "arguments")) err))))
    (let [module (compiler/read-module
                   "(ns calls {:outputs [:c-header :glsl]}) (defn f [:-> double] (unknown))")]
      (assert (try (compiler/compile-module module "calls.cjc" {:standalone true}) false
                   (catch clojure.lang.ExceptionInfo e (= :c-header (:output (ex-data e)))))))))

(defn host-tests [dir]
  (let [emit #(-> (compiler/read-module (str "(ns host.h {:outputs [:c-header] " %1 "})\n" %2))
                  (compiler/compile-module "host.h.cjc" {:standalone true}) first :code)
        code (emit ""
                   "(defn make-pair [x :- int, :-> Pair] (init Pair x 2))
                    (defn read-x [p :- (* (const (typedef Pair))), :-> int] p->x)
                    (defn read-y [p :- (* Pair), :-> int] p->y)
                    (defn ^:export store [p :- (* (typedef Pair)), :-> void]
                      (when (not p) (return))
                      (set! (deref p) (make-pair 3))
                      (set! saved (deref p)))
                    (defn test [:-> int]
                      (var bytes :- (array (typedef Byte) 4))
                      (var log :- (array char 4))
                      (memcpy bytes \"a\\n\\t\" 4)
                      (memcpy log bytes 4)
                      (when (not= (get log 1) 10) (return 0))
                      (when (not= (get log 2) 9) (return 0))
                      (var pair :- Pair (make-pair 1))
                      (store (addr pair))
                      (+ (read-x (addr pair)) (read-y (addr saved))))")
        source (fs/file dir "host.c")
        exe (str (fs/path dir "host"))]
    (assert (str/includes? code "\nvoid store(Pair *p)"))
    (assert (str/includes? code "static inline Pair make_pair"))
    (doseq [bad [":exports [missing]" ":exports [f f]" ":exports f"]]
      (assert (try (emit bad "(defn f [:-> int] 1)") false
                   (catch clojure.lang.ExceptionInfo _ true)) bad))
    (doseq [bad ["(ns f.h {:outputs [:c-header]}) (defn f [^:export x :- int, :-> int] x)"
                 "(ns f.h {:outputs [:c-header]}) (defn ^:private f [:-> int] 1)"
                 "(ns f.h {:outputs [:c-header]}) (extern ^:export f [:-> int])"
                 "(ns f.c {:outputs [:c]}) (defn ^:export f [:-> int] 1)"
                 "(ns f {:outputs [:c-header :glsl]}) (defn ^:export f [:-> double] 1.0)"]]
      (assert (try (compiler/read-module bad) false
                   (catch clojure.lang.ExceptionInfo _ true)) bad))
    ;; Shared storage can have a single owner even when the owner exports no functions.
    (let [forms "(var shared-count :- int) (defn count-up [:-> void] (set! shared-count (+ shared-count 1)))"
          owner (fs/file dir "owner.c")]
      (spit owner (str (emit "" forms) "void step(void) { count_up(); }"))
      (spit source (str (emit "" "(extern shared-count :- int) (extern step [:-> void])")
                        "int main(void) { step(); return shared_count != 1; }"))
      (run {} "clang" "-std=c99" "-fno-common" (str owner) (str source) "-o" exe)
      (run {} exe)
      (assert (try (compiler/emit :c (compiler/read-forms forms) {:shared? true}) false
                   (catch clojure.lang.ExceptionInfo _ true))))
    (let [flags "(defn choose [n :- unsigned, :-> unsigned]
                   (var result :- unsigned n)
                   #(if (and ENABLE (not SKIP))
                     (set! result (+ n 1))
                     (set! result (- n (unsigned 1))))
                   #(when (or EXTRA MORE) (set! result (* 2 n)))
                   (var copy :- (typedef Count))
                   (set! copy (cast Count result))
                   (cast unsigned copy))"]
      (spit source (str "typedef unsigned Count;\n" (emit "" flags)
                        "int main(void) { return choose(5) != EXPECT; }"))
      (doseq [[expect defs] [[4 []] [4 ["-DENABLE=0"]] [6 ["-DENABLE"]] [4 ["-DENABLE" "-DSKIP"]] [10 ["-DMORE"]]]]
        (apply run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe (str "-DEXPECT=" expect) defs)
        (run {} exe))
      (assert (try (compiler/emit :c (compiler/read-forms "(defn f [:-> void] #(when MODE (return)))")
                                  {:shared? true}) false
                   (catch clojure.lang.ExceptionInfo _ true))))
    (let [pointer "(defn identity-ptr [p :- (* (const char)), :-> (* (const char))] p)"]
      (spit source (str (emit "" (str "(extern label [:-> (* (const char))]) " pointer))
                        "const char *label(void) { return \"ok\"; }\n"
                        "int main(void) { return identity_ptr(label())[0] != 'o'; }"))
      (run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe)
      (run {} exe)
      (assert (try (compiler/emit :c (compiler/read-forms pointer) {:shared? true}) false
                   (catch clojure.lang.ExceptionInfo _ true))))
    (assert (str/includes? code "read_x(const Pair *p)"))
    (assert (str/includes? code "read_y(struct Pair *p)"))
    (spit source (str "#include <string.h>\ntypedef unsigned char Byte;\ntypedef struct Pair { int x, y; } Pair; static Pair saved;\n" code
                      "int main(void) { store(0); return test() != 5; }"))
    (run {} "clang" "-std=c99" "-Wall" "-Werror" (str source) "-o" exe)
    (run {} exe)
    (doseq [bad ["(defn f [:-> void] (return 1))"
                 "(defn f [:-> void] (set! (deref) 1))"
                 "(defn f [:-> int] (local saved 0) (set! saved 1) saved)"
                 "(defn f [:-> int] (local last-ms 0) (set! last_ms 1) last-ms)"
                 "(defn f [:-> int] (set! (fetch) 1) 0)"
                 "(defn f [x :- Pair, :-> void] (set! x saved))"
                 "(defn f [:-> int] #(if MODE 1 2))"
                 "(defn f [:-> void] #(when (fetch) (return)))"
                 "(defn f [:-> void] #(when MODE))"
                 "(defn f [:-> void] #(if MODE (return)))"
                 "(defn f [:-> void] #(if MODE (return) (return 1)))"
                 "(defn f [:-> (* (array int 3))] 0)"
                 "(defn f [:-> Pair] (init Other 0))"
                 "(defn f [:-> Pair] (init Pair))"]]
      (assert (try (emit "" bad) false (catch clojure.lang.ExceptionInfo _ true)) bad))))

(defn reader-tests []
  (let [[form] (compiler/read-forms
                 "; skip #(when OFF ...) 2f\r\n  #(when A\n    #(if B (draw) (hide)))")]
    (assert (= '(pp/when A (pp/if B (draw) (hide))) form))
    (assert (= {:row 2 :col 3 :end-row 3 :end-col 27} (meta form)) (meta form))
    (assert (= 5 (:col (meta (last form))))))
  (let [[name arg data] (compiler/read-forms "^:export run, cam->view.x {:values [0x1f +1 -2 1e3 true false 012 -0x20]}")]
    (assert (and (= name 'run) (:export (meta name)) (= 1 (:col (meta name)))))
    (assert (= 'cam->view.x arg))
    (assert (= {:values [31 1 -2 1000.0 true false 10 -32]} data)))
  (assert (= ["a\n\";#(when X)\\\t" 'std/move '/]
             (compiler/read-forms "\"a\\n\\\";#(when X)\\\\\\t\" std/move /")))
  (assert (= ["-0.0f" "1.234567890123456789f" "1e-05f"]
             (mapv :text (compiler/read-forms "-0f,1.234567890123456789F 1e-05f"))))
  (doseq [[source col] [["(x" 1] ["[x)" 3] ["{:x}" 1] ["{:a 1 :a 2}" 1]
                        ["\"open" 1] ["\"\\z\"" 1] ["#()" 1] ["#(foo 2)" 1]
                        ["#pp (when A (draw))" 1] ["#=(eval 1)" 1] ["^:export" 1]
                        ["0x" 1] ["09" 1] ["-1e" 1] ["1.0ff" 1] ["1e999" 1] ["1/2" 1]]]
    (assert (try (compiler/read-forms (str "; comment\r\n" source)) false
                 (catch clojure.lang.ExceptionInfo e
                   (= {:row 2 :col col} (select-keys (ex-data e) [:row :col])))) source)))

(defn float-tests []
  (let [forms (compiler/read-forms
                "(defn sample [x :- float, :-> float]\n  (fminf 1 (/ (fabsf x) 0.5f)))")
        code (compiler/emit :c forms {})]
    (assert (str/includes? code "return fminf(1, (fabsf(x) / 0.5f));"))
    (let [[s name x y z after] (compiler/read-forms
                                 "\" 0.25f \" gain-1f -0.0f 1f 1.25e-3F after ; 2f\n")]
      (assert (= [" 0.25f " 'gain-1f "-0.0f" "1.0f" "1.25e-3f"]
                 [s name (:text x) (:text y) (:text z)]))
      (assert (= 37 (:col (meta after))) (meta after)))
    (doseq [[target source] [[:c "(defn f [:-> double] 0.5f)"]
                             [:c "(defn f [:-> float] (min (fabsf 1f) 2f))"]
                             [:glsl "(defn f [:-> double] (atan2 1.0))"]
                             [:c "(defn f [:-> float] 0.5M)"]
                             [:glsl "(defn f [:-> double] (float 1f))"]
                             [:glsl "(defn f [:-> double] (fminf 1.0 2.0))"]]]
      (assert (try (compiler/emit target (compiler/read-forms source) {}) false
                   (catch clojure.lang.ExceptionInfo _ true)) source))))

(defn literal-binding-tests []
  (doseq [[target result short explicit]
          [[:c "float" "(local x -0.0f) x" "(local x :- float -0.0f) x"]
           [:c "bool" "(var x false) x" "(var x :- bool false) x"]
           [:c "float" "(let [x 1f y :- float, x] y)" "(let [x :- float, 1f y :- float, x] y)"]
           [:c "int" "(loop [x 1] (let [y 2] (+ x y)))"
                     "(loop [x :- int, 1] (let [y :- int, 2] (+ x y)))"]
           [:glsl "double" "(let [x 1e-5] x)" "(let [x :- double, 1e-5] x)"]]]
    (let [emit #(compiler/emit target (compiler/read-forms (str "(defn f [:-> " result "] " % ")")) {})]
      (assert (= (emit explicit) (emit short)) short))))

(defn dependency-tests []
  (let [emit #(compiler/compile-module
                (compiler/read-module
                  (str "(ns test.h {:outputs [:c-header]} " % ")\n"
                       "(defn f [:-> void] (set! out (+ counter unlisted)))"))
                "test.h.cjc" {:standalone true})]
    (assert (= (emit "") (emit "(:globals [\"a.h\" :reads [counter]])")
               (emit "(:globals [\"b.c\" :writes [out]])")
               (emit "(:globals [\"a.h\" :reads [counter unused] :writes [counter]]
                                [\"b.c\" :writes [out]])")))
    (doseq [bad ["(:globals)" "(:globals [host :reads [x]])" "(:globals [\"\" :reads [x]])"
                 "(:globals [\"a.h\"])" "(:globals [\"a.h\" :reads x])"
                 "(:globals [\"a.h\" :writes [host/x]])" "(:globals [\"a.h\" :reads [x :- int]])"
                 "(:globals [\"a.h\" :reads [x] :reads [y]])" "(:globals [\"a.h\" :uses [x]])"
                 "(:globals [\"a.h\" :reads [x]]) (:globals [\"b.h\" :writes [y]])"]]
      (assert (try (emit bad) false (catch clojure.lang.ExceptionInfo _ true)) bad)))
  (let [emit #(compiler/emit :c (compiler/read-forms
                                 (str "#(include \"host.h\"" % ")\n"
                                      "(defn f [:-> int] (unlisted (lookup)))"))
                             {:include-paths {"host.h" "../host.h"}})
        bare (emit "")]
    (assert (str/includes? bare "#include \"../host.h\""))
    (assert (= bare (emit " :refer [lookup unused]"))))
  (doseq [form ["#(define FOO 1)" "#[include \"host.h\"]" "#(include \"host.h\" :refer [1])"]]
    (assert (try (compiler/emit :c (compiler/read-forms (str "\n  " form " (defn f [:-> int] 0)")) {}) false
                 (catch clojure.lang.ExceptionInfo e
                   (= {:row 2 :col 3} (select-keys (merge (meta (:form (ex-data e))) (ex-data e)) [:row :col])))) form))
  (doseq [bad ["(pp/when X (f))" "(include \"host.h\")"]]
    (assert (try (compiler/emit :c (compiler/read-forms (str bad " (defn f [:-> int] 0)")) {}) false
                 (catch clojure.lang.ExceptionInfo _ true)) bad)))

(defn negative-tests []
  (doseq [[target body] [[:c "(local x (sin 1.0)) x"]
                         [:c "(var x (+ 1.0 2.0)) x"]
                         [:c "(let [x 1.0 y x] y)"]
                         [:c "(loop [x (sin 1.0)] x)"]
                         [:c "(loop [x 1.0] (let [y x] y))"]
                         [:glsl "(let [x (sin 1.0)] x)"]]]
    (let [forms (compiler/read-forms (str "(defn f [:-> double] " body ")"))]
      (assert (try (compiler/emit target forms {}) false
                   (catch clojure.lang.ExceptionInfo e
                     (str/includes? (ex-message e) "Expected name :- type value"))) body)))
  (doseq [bad ["(defn ^int f [^int x] x)"
               "(defn f [:-> int] (call handlers))"
               "(defn f [:-> int] (call handlers [0]))"
               "(defn f [:-> int] (call-in handlers []))"
               "(defn f [:-> int] (call-in handlers 0))"
               "(defn f [:-> void] (call-in handlers [0.5 .update]))"
               "(defn f [:-> int] ((get handlers 0) 1))"
               "(defn call-in [:-> int] 0)"
               "(defn ^void f [^{:tag ints :length 4} out] (set! out 0 1))"
               "(defn f [:-> int] (local ^int x 1) x)"
               "#(include \"extra.h\" [other 2]) (defn f [:-> int] 0)"
               "#(include \"extra.h\" :only [x]) (defn f [:-> int] 0)"
               "#(include \"extra.h\" :refer x) (defn f [:-> int] 0)"
               "#(include \"extra.h\" :refer [x :- int]) (defn f [:-> int] 0)"
               "#(include \"extra.h\" :refer [host/x]) (defn f [:-> int] 0)"
               "#(include \"extra.h\" :refer [x] :refer [y]) (defn f [:-> int] 0)"
               "(defn write [p :- (* float) :-> void] (set! (deref p) 1f))
                (defn f [p :- (* (const float)) :-> void] (write p))"
               "(defn f [p :- (* (const float)) :-> void] (set! (deref p) 1f))"
               "(defn f [p :- (* (const float)) :-> void] (set! p 0 1f))"
               "(defn f [p :- (* (const camera)) :-> void] (set! p->x 1f))"
               "(defn f [p :- (* (const camera extra)), :-> int] 1)"
               "(defn f [p :- (* (const (typedef Pair))), :-> void] (set! p->x 1))"
               "(defn f [p :- (* (typedef Pair extra)), :-> void] (return))"
               "(defn f [a :- (array int 3) :-> int] (aget a 0))"
               "(defn f [a :- (array int 3) :-> void] (aset a 0 1))"
               "(defn f [a :- (array int 3) :-> int] (get a [0]))"
               "(defn f [a :- (array int 3) :-> int] (get a 0 1))"
               "(defn f [a :- (array int 3) :-> int] (get-in a []))"
               "(defn f [a :- (array int 3) :-> int] (get-in a 0))"
               "(defn f [a :- (array int 3) :-> int] (get-in a [.x]))"
               "(defn f [a :- (array int 3) :-> void] (set-in! a [0]))"
               "(defn f [a :- (array int 3) :-> void] (set-in! a [] 1))"
               "(defn f [a :- (array int 3) :-> void] (set! a 0 1 2))"
               "(defn f [a :- (array (const (struct point)) 3) :-> void] (set-in! a [0 .x] 1))"
               "(defn f [a :- (array (const int) 3) :-> void] (set! (get a 0) 1))"
               "(defn f [out :- (array int 0) :-> void] (set! out 0 1))"
               "(defn f [out :- (array float 4) :-> void] (set! out 0 1))"
               "(defn f [a :- (array (const int) 3) :-> void] (set! a 0 1))"
               "(defn f [a :- (array int 3) :-> int] (get-in a [0 1]))"
               "(defn f [a :- (array int 3) :-> int] (get a 0.5))"
               "(defn f [:-> int] (var a :- (array (const int) 3)) (get a 0))"
               "(defn f [:-> int] (local a :- (array int 2) [1]) (get a 0))"
               "(defn f [:-> int] (static a :- (array int 2 2) [[1] [2 3 4]]) 1)"
               "(defn f [:-> int] (static a :- (array int 2 0) [[] []]) 1)"
               "(defn f [a :- (* (array int)), :-> int] 1)"
               "(defn f [a :- (* (array (const int) 2)), :-> void] (set-in! a [0 1] 0))"
               "(defn f [a :- (array int 2 2), :-> void] (set! a 0 (get a 1)))"
               "(defn f [a :- (array int 2 2), :-> int] (local p :- (* (array int 3)) a) 0)"
               "(defn f [a :- (array (const int) 2 2), :-> int] (local p :- (* (array int 2)) a) 0)"
               "(defn f [:-> void] (var n 2) (dotimes [i n] (break)))"
               "(defn f [:-> void] (dotimes [i (count-rows)] (break)))"
               "(defn f [:-> int] (local a :- (array int 2) [1 2.0]) (get a 0))"
               "(defn f [:-> int] (local a :- (array (const int) 1) [1]) (set! a 0 2) (get a 0))"
               "(defn f [a :- (array float 3) :-> void] (set! a 0 1f))
                (defn g [x :- (array (const float) 3) :-> void] (f x))"
               "(defn f [a :- (array int 3) :-> int] (get a 0))
                (defn g [x :- (array int 2) :-> int] (f x))"
               "(defn f [out :- (array int n) :-> void] (set! out 0 1))"
               "(defn f [:-> int] (local p :- (struct a) (init (struct a b) 1)) p.x)"
               "(defn f [:-> int] (bit-or 1 1.0))"
               "(defn f [:-> int] (bit-not (unsigned 1)))"
               "(defn f [:-> int] (bit-shift-left 2))"
               "(defn f [:-> int] (f 1))"
               "(defn f [x :- float] x)"
               "(defn f [:-> int] (local x (external)) x)"
               "(defn f [:-> int] host/bad-argument)"
               "(defn f [:-> int] (invalid.ns/name))"
               "(defn f [:-> int] (later)) (defn later [:-> int] 1)"
               "(defn f [:-> int] 1) (defn g [:-> int] (f 1))"
               "(defn f [:-> void] (log-value 1)) (defn g [:-> int] (f))"
               "(defn f [:-> int] (min (external) 1))"
               "(defn f [x :- (typedef A B) :-> float] x.a)"
               "(defn f [x :- int, :-> int] (local y :- int 1) (set! y x) y)"
               "(defn f [p :- (* sample) :-> int] (local y p->field) y)"
               "(defn f [p :- (* sample) :-> int] p->)"
               "(defn f [p :- (* sample) :-> int] p..value)"
               "#(include \"table.h\" [table :- int, 2]) (defn f [:-> int] 0)"
               "(defn f [:-> int] (get-in table [0 1.0]))"
               "(defn f [my-table :- (array (const int) 2), :-> void] (set! my_table 0 1))"
               "(defn f [out :- (array int), :-> void] (set! out 0 1))"
               "(defn f [out :- (array int 4), :-> void] (set! out 0 1.0))"
               "(defn f [:-> void] (case 1))"
               "(defn f [:-> void] (case 1 2 (return) 2 (return)))"
               "(defn f [:-> void] (case 1 (+ 1 2) (return)))"
               "(defn f [:-> void] (dotimes [i -1] (break)))"
               "(defn f [:-> void] (dotimes [i 1 j] (break)))"
               "(defn f [:-> void] (dotimes [i 1 j 0] (break)))"
               "(defn f [:-> void] (dotimes [a-b 1 a_b 2] (break)))"
               "(defn f [j :- int, :-> void] (dotimes [i 1 j 2] (break)))"
               "(defn f [:-> int] (dotimes [i 2] (set! i 1)) 1)"
               "(defstruct point []) (defn f [:-> int] 0)"
               "(defstruct point [a-b :- float, a_b :- int]) (defn f [:-> int] 0)"
               "(defstruct point [x :-]) (defn f [:-> int] 0)"
               "(defn f [:-> int] (static x :- void) 0)"
               "(defn f [:-> int] (cast int 1 2))"
               "(extern f [a :- int, a :- int, :-> void]) (defn g [:-> int] 0)"
               "(extern f [x :- int]) (defn g [:-> int] 0)"
               "(extern a :- int 2)"
               "(defn f {:fn-prefix \"bad\"} [:-> int] 1)"
               "(defn f {:typo API} [:-> int] 1)"
               "(defn f [:-> int] (var a :- (array int (+ 2 3))) 0)"
               "(defn f [n :- size_t, :-> void] (dotimes [i n] (break)))"
               "(defn f [n :- int, :-> void] (dotimes [i :- size_t, n] (break)))"
               "(defn f [n :- int, :-> int] (static x :- int n) x)"
               "(defn f [:-> int] (static x :- int (next-value)) x)"
               "(defn f [:-> int] (static x 1) (set! x 1.5) x)"
               "(enum A A) (defn f [:-> int] A)"
               "(enum [A 1] A)"
               "(enum [A])"
               "(defn f [:-> void] (objc/send enc))"
               "(defn f [:-> void] (objc/send enc bind 1))"
               "(defn f [:-> void] (objc/send enc :bind 1 :atIndex))"
               "(defn f [:-> void] (objc/send enc :not-valid 1))"
               "(defn f [:-> void] (local row :- (& (const Row)) source) (set! row.count 1))"
               "(defn f [state :- (& void), :-> int] 0)"
               "(defn f [state :- (& (const Status)), :-> void] (set! state.value 2))"
               "(defn f [rows :- (& (const Rows)), :-> void] (set-in! rows [0 .count] 7))"
               "(defn f [:-> void] (doseq [x items] (visit x)))"
               "(defn f [:-> void] (doseq [x :- int, items] (set! x 1)))"
               "(defn f [state :- (& Foo Bar), :-> int] 0)"
               "(enum [A 1 2])"
               "(defstruct (typedef int) [x :- int])"
               "#(include \"../other.h\") (defn f [:-> int] 1)"]]
    (let [input (str "(ns test.h {:outputs [:c-header]}) #(include \"table.h\") " bad)]
      (assert (try (compiler/compile-module (compiler/read-module input) "test.h.cjc" {:standalone true})
                   false
                   (catch clojure.lang.ExceptionInfo _ true)) bad)))
  (doseq [body ["(when (< 1 2) (return 1.0)) 0" "(if (< 1 2) (return 1)) 0"
                "(var i :- int) i" "(let [a :- int, 1 b :- float] a)" "(local i :- float 1) i"
                "(local ^int i :- int 1) i" "(break) 0" "(continue) 0" "(var i :- int 0) (set! i 1.0) i"
                "(let [i :- int, 0] (set! i 1) i)" "(var i :- int 0) (var i :- int 2) i"
                "(while 1 (break)) 0"
                "(var i :- int 0) (when (< i 1) (break)) i" "(min (+ 1 2) 3)"]]
    (assert (try (compiler/emit :c (compiler/read-forms (str "(defn f [:-> int] " body ")")) {})
                 false
                 (catch clojure.lang.ExceptionInfo _ true)) body))
  ;; The other target has a direct intrinsic and can accept the same call.
  (doseq [[target expr] [[:c "(mix (sin x) 1.0 x)"]
                         [:glsl "(sinh (sin x))"]]]
    (let [forms (compiler/read-forms (str "(defn f [x :- double, :-> double] " expr ")"))
          other (if (= target :c) :glsl :c)]
      (assert (try (compiler/emit target forms {})
                   false
                   (catch clojure.lang.ExceptionInfo e
                     (str/includes? (ex-message e) "repeated argument"))))
      (assert (= 1 (count (re-seq #"sin\(x\)" (compiler/emit other forms {})))))))
  (doseq [[target input options] [[:c "(defn f [:-> int] (recur 1))" {}]
                                  [:glsl "(defn f [a :- (* (array double 2)), :-> double] 1.0)" {}]
                                  [:c "(defn f [:-> int] (static a :- (array int 1 1) [[1]]) 1)" {:shared? true}]
                                  [:glsl "(defn f [v :- vec2, :-> double] (v.x))" {}]
                                  [:glsl "(defn f [:-> double] (call-in handlers [0]))" {}]
                                  [:c "(defn f [:-> double] (call handlers 0))" {:shared? true}]
                                  [:glsl "(defn f [v :- vec2, :-> double] (.x v))" {}]
                                  [:glsl "(defn f [v :- vec2, :-> double] (.y v))" {}]
                                  [:glsl "(defn f [p :- (typedef Rotation), :-> double] p.x)" {}]
                                  [:c "(defn f [p :- Rotation, :-> double] p.x)" {:shared? true}]
                                  [:glsl "(defn f [x :- (struct point) :-> (struct point)] x)" {}]
                                  [:glsl "(defn f [:-> double] (f))" {}]
                                  [:c "(defn f [:-> double] (f))" {:shared? true}]
                                  [:glsl "(defn f [:-> double] (var x 1.0) x)" {}]
                                  [:glsl "(defn f [:-> double] (while (< 0.0 1.0) (break)) 1.0)" {}]
                                  [:c "(defn f [:-> int] (loop [i :- int, 1] (recur 1.0)))" {}]
                                  [:c "(defn f [:-> int] (loop [i :- int, 1] (+ (recur i) 1)))" {}]
                                  [:c "(defn f [:-> int] (loop [i :- int, 1] (if (< i 2) (recur 2) 1.0)))" {}]
                                  [:c "(defn f [x-y :- int, :-> int] (loop [x_y :- int, 1] x_y))" {}]
                                  [:glsl "(defn f [:-> double] (loop [x :- double, 1.0] x))" {}]
                                  [:glsl "(defn f [state :- (* flex-endpoint) :-> double] state->progress)" {}]
                                  [:glsl "(defn f [x :- double, :-> double] (mix x (vec2 x x) x))" {}]
                                  [:c "(defn f [x :- double, :-> double] y)" {:shared? true}]
                                  [:glsl "(defn f [x :- double, :-> double] y)" {}]
                                  [:c "(defn f [x :- double, :-> double] (let [a-b :- double, x a_b :- double, x] x))" {}]
                                  [:c "(defn f [x :- double, :-> double] (set! x 0.0) x)" {}]]]
    (assert (try (compiler/emit target (compiler/read-forms input) options)
                 false
                 (catch clojure.lang.ExceptionInfo _ true))
            (str "Accepted invalid source " input))))

(defn regeneration-test [dir]
  ;; Exercise the command in a disposable tree, including paths with no final newline.
  (let [script "tools/cjc/generate.clj"
        invoke #(p/shell {:dir dir :continue true :shutdown p/destroy :out :string :err :string}
                         "bb" script %)
        targets (cjc.generate/outputs cjc.generate/all-targets)]
    (doseq [name (concat [script "tools/cjc/reader.clj" "tools/cjc/compiler.clj"
                          "tools/cjc/compile.clj" "tools/cjc/build.edn"]
                         (mapcat #(:files (cjc.generate/discover %)) cjc.generate/all-targets))]
      (fs/create-dirs (fs/parent (fs/path dir name)))
      (fs/copy (path name) (fs/path dir name)))
    (let [header (fs/file dir "src/_common/_cjc/resolution.h")
          generate #(p/shell {:dir dir :shutdown p/destroy :out :string} "bb" script)]
      (assert (pos? (:exit (invoke "--check"))))
      (assert (not (fs/exists? header)))
      (generate)
      (doseq [header (mapcat val (cjc.generate/refresh true cjc.generate/all-targets))
              :when (str/includes? header "/_cjc/")]
        (assert (= (slurp (path header)) (slurp (fs/file dir header)))))
      (assert (= (common "webgl/_cjc/camera.c") (slurp (fs/file dir "src/_common/webgl/_cjc/camera.c"))))
      (assert (= (common "_cjc/resolution.h") (slurp header)))
      (spit header "// stale\n" :append true)
      (assert (pos? (:exit (invoke "--check"))))
      (generate)
      (assert (= (common "_cjc/resolution.h") (slurp header)))
      (assert (empty? (:out (generate)))))
    ;; Game builds should point at the module even for template fragments.
    (doseq [[flag input] [["--marathon" (first (:standalone (cjc.generate/discover :marathon)))]
                          ["--manifold" "src/manifold/Aim.h.cjc"]
                          ["--manifold" "src/manifold/Camera.h.cjc"]
                          ["--manifold" "src/manifold/Render.h.cjc"]
                          ["--common" "src/_common/projection_math.h.cjc"]
                          ["--film" "src/_common/projection.cjc"]]]
      (let [source (fs/file dir input)
            original (slurp source)]
        (spit source (str original "\n(defn broken [x :- double, :-> double]\n  (sin x x))\n"))
        (let [{:keys [exit err]} (invoke flag)]
          (assert (and (pos? exit) (str/includes? err (str input ":"))
                       (str/includes? err ":3: ") (str/includes? err "Invalid call sin")
                       (str/includes? err "  (sin x x))\n  ^")
                       (not (str/includes? err "Stack trace"))) err))
        (spit source original)))
    (doseq [header (get-in cjc.generate/builds [:common :guarded-headers])
            :let [output (cjc.generate/output-path header)]]
      (assert (= (slurp (path output)) (slurp (fs/file dir output)))))
    (let [directive "#include_cjc \"a.cjc\""]
      (assert (= (str "#include \"a.h\"\n" cjc.generate/banner "a.cjc\nbody\n")
                 (cjc.generate/assemble (str "#include \"a.h\"\n" directive "\n") [["a.h" "a.cjc" "body"]])))
      (doseq [bad ["" (str directive "\n#include_cjc bad") "#include_cjc \"other.cjc\"" (str directive "\n" directive) (str directive "\n#include_cjc \"extra.clj\"")]]
        (assert (try (cjc.generate/assemble bad [["a.h" "a.cjc" "body"]]) false
                     (catch clojure.lang.ExceptionInfo _ true)))))
    ;; All projection sections must be restored from source in one pass.
    (let [f (fs/file dir "src/_common/_cjc/projection.h")
          original (slurp f)]
      (spit f (str cjc.generate/banner "stale\n"))
      (p/shell {:dir dir :shutdown p/destroy :out :string} "bb" script)
      (assert (= original (slurp f))))
    (doseq [name (distinct (map first targets))]
      (let [output (cjc.generate/output-path name)
            f (fs/file dir output)
            template (fs/file dir (str name ".in"))
            original (slurp (path output))]
        (assert (not (fs/exists? (fs/path dir name))))
        (assert (= original (slurp f)))
        (spit template "\n// keep" :append true)
        (let [result (invoke "--check")]
          (assert (and (pos? (:exit result)) (str/includes? (:err result) "Stale"))))
        (assert (= original (slurp f)))
        (assert (zero? (:exit (p/shell {:dir dir :shutdown p/destroy :out :string} "bb" script))))
        (assert (= (str original "\n// keep") (slurp f)))))
    (assert (zero? (:exit (invoke "--check"))))
    (assert (str/includes? (:err (invoke "unknown")) "Unknown CJC target"))
    (with-redefs [cjc.generate/builds {:a {:depends [:b]} :b {:depends [:a]}}]
      (assert (try (cjc.generate/resolve-targets [:a]) false
                   (catch clojure.lang.ExceptionInfo e (str/includes? (ex-message e) "Cyclic")))))
    (let [folder (fs/create-dirs (fs/path dir "src/q1/new"))
          file #(fs/file folder %)
          header (fs/file dir "src/_common/_cjc/resolution.h")]
      (spit (file "fresh.h.cjc") "(ns fresh.h {:outputs [:c-header]}) (defn f [:-> int] 7)")
      (spit header "// stale\n" :append true)
      (assert (zero? (:exit (invoke "film"))))
      (assert (not (fs/exists? (file "_cjc/fresh.h"))))
      (assert (str/ends-with? (slurp header) "// stale\n"))
      (spit (file "fresh.cjc") "(ns fresh {:outputs [:c-header :cpp]}) (defn g [:-> int] 8)")
      (assert (str/includes? (:err (invoke "q1")) "Multiple sources produce"))
      (assert (str/ends-with? (slurp header) "// stale\n"))
      (assert (not (fs/exists? (file "_cjc"))))
      (fs/delete (file "fresh.cjc"))
      (assert (zero? (:exit (invoke "q1"))))
      (assert (= (common "_cjc/resolution.h") (slurp header)))
      (assert (fs/regular-file? (file "_cjc/fresh.h")))
      (spit (file "_cjc/ignored.cjc") "invalid")
      (assert (zero? (:exit (invoke "--q1")))))))

;; Compare the complete Win64 camera and extract the pure helper for
;; native C, C++ and Wasm tests that cannot import the game's Win64 hooks.
(defn aim-tests [dir]
  (run {} "bb" (str (file "manifold.clj")))
  (let [rotation (re-find #"(?m)^typedef struct \{[^}]+\} Rotation;"
                          (slurp (path "src/manifold/camera.c.in")))
        similarity #(re-find #"(?ms)^static float similarity\(.*?^\}" (slurp %))
        original (similarity (file "manifold/reference.h"))
        generated (similarity (path "src/manifold/_cjc/Aim.h"))]
    (assert (and rotation original generated) "Review Manifold Garden's Rotation and similarity")
    (spit (fs/file dir "reference_aim.h") (str rotation "\n" original "\n"))
    (spit (fs/file dir "generated_aim.h") generated)))

(defn webgl-camera [dir]
  ;; Exercise the same synchronous Wasm build and JS entry points as the renderer.
  (load-file (path "src/_common/build.clj"))
  (let [build (resolve 'flex-build/camera)
        bundle (str (fs/path dir "build/flex-camera.js"))]
    (build dir)
    (let [stamp (fs/last-modified-time bundle)]
      (build dir)
      (assert (= stamp (fs/last-modified-time bundle))))
    (let [result (run {} "node" "-e"
                  "const assert = require('node:assert/strict');
                   require(process.argv[1])().then(c => {
                     const frame = (angle, now) => c._frame(angle, 0, 1, .5625, 1280, 720, now);
                     assert.equal(frame(0, 0), 0);
                     assert.equal(c._frame_visibility(0, 0), 0);
                     assert.equal(frame(130, 100), 75);
                     assert.equal(c._degrees(), 130);
                     assert.equal(c._detail_weight(), 1);
                     assert.deepEqual([0,1,2,3,4,5].map(i => c._size_for(i)), [1024,1024,64,1024,1024,1024]);
                     assert.equal(c._project_ray(0, 0, 1, 0, 16/9, 1, .5625), 1);
                     assert.deepEqual([c._projected_u(), c._projected_v()], [.5, .5]);
                     assert.equal(c._frame_visibility(1, 100), 0);
                     assert.equal(c._frame_visibility(1, 200), .5);
                     for (const [angle, now, blend] of [[360,200,0],[360,300,.5],[360,400,1],[180,500,1],[180,600,.5]]) {
                       assert.equal(frame(angle, now) & 63, 63);
                       assert.equal(c._endpoint(), blend);
                     }
                     assert.ok(c._step_angle(100, 90, .1) > 100);
                     assert.equal(c._fade(300), 0);
                     console.log('Verified all 11 WebGL camera exports');
                   });" bundle)]
      (assert (= result "Verified all 11 WebGL camera exports") result)
      (println result))))

(defn native [dir]
  (cjc.compile/compile! (file "coverage.h.cjc") dir #{})
  (let [out #(str (fs/path dir %))]
    (run {} "bb" (str (file "compile.clj")) "--debug" (path "src/_common/resolution.h.cjc") (out "debug"))
    (doseq [lang ["c" "c++" "objective-c" "objective-c++"]]
      (run {} "clang" "-x" lang "-Werror" "-fsyntax-only" "-I" (out "debug") "-I" (path "src/_common/_cjc") "-I" (path "src/_common")
           (path "src/_common/tests/test_resolution.c")))
    (aim-tests dir)
    (doseq [header (conj (get-in cjc.generate/builds [:common :guarded-headers]) "src/_common/projection.h")
            :let [source (str header ".cjc")
                  code (last (cjc.generate/section header source {:debug-file source :standalone true :gnu89? true}))
                  debug (out (str "debug/" (fs/file-name header)))]]
      (assert (str/includes? code "#line "))
      (assert (str/includes? code (pr-str source)))
      (spit debug (if (= header "src/_common/projection.h")
                    (cjc.generate/assemble (slurp (path (str header ".in")))
                                           (for [[name input original] (cjc.generate/outputs #{:common})
                                                 :when (= header name)]
                                             [name input (if (= input source) code original)]))
                    (str "#include <math.h>\n" code)))
      (when (= header "src/_common/projection.h")
        (run {} "clang++" "-x" "c++" "-std=c++17" "-pedantic-errors" "-fsyntax-only" debug))
      ;; OpenCE uses GNU89 on the web and on desktop.
      (run {} "clang" "-x" "c" "-std=gnu89" "-Werror" "-fsyntax-only" "-I" (path "src/_common/_cjc") "-I" (path "src/_common") debug)
      (doseq [lang ["c" "c++" "objective-c" "objective-c++"]]
        (run {} "clang" "-x" lang "-Werror" "-fsyntax-only" "-I" (path "src/_common/_cjc") "-I" (path "src/_common") debug)))
    (let [flags ["-O2" "-I" dir "-I" (path "src/_common/_cjc") "-I" (path "src/_common") (str (file "compare.c")) "-o"]]
      (apply run {} "cc" "-std=c99" (concat flags [(out "compare")]))
      (println "C" (run {} (out "compare")))
      (apply run {} "c++" "-x" "c++" "-std=c++17" (concat flags [(out "cpp")]))
      (println "C++" (run {} (out "cpp")))
      (apply run {} "emcc" "-sSINGLE_FILE" "-sENVIRONMENT=node" (concat flags [(out "wasm.js")]))
      (println "Wasm" (run {} "node" (out "wasm.js"))))
    (run {} "emcc" "-O2" "-sSINGLE_FILE" "-sENVIRONMENT=node" "-I" (path "src/_common")
         (str (file "capture_debug.c")) "-o" (out "capture-debug.js"))
    (run {} "node" (out "capture-debug.js"))
    (println "Freeze generation, capture serial and skipped faces passed")
    (run {} "clang" "-std=c99" (path "tools/checks/sm64/display_list.c") "-lm" "-o" (out "display-list"))
    (println (run {} (out "display-list")))
    (doseq [test ["software" "present"]]
      (run {} "cc" "-std=c99" "-O2" "-I" (path "src/_common")
           (path (str "tools/checks/quake/" test ".c")) "-o" (out test))
      (run {} (out test))
      (println "Quake renderer check passed" test))
    (doseq [test ["lens" "arcboard"]]
      (run {} "c++" "-std=c++17" "-O2" "-I" (path "src/_common")
           (path (str "tools/checks/marathon/" test ".cpp")) "-o" (out test))
      (println "Marathon" (run {} (out test))))
    (run {} "cc" "-O2" (path "src/_common/_cjc/bake_resolution.c") "-lm" "-o" (out "bake"))
    (p/shell {:out (fs/file dir "table.h") :shutdown p/destroy} (out "bake"))
    (run {} "cmp" (path "src/_common/resolution_table.h") (out "table.h"))
    (println "Resolution table identical")))

(binding [*out* *err*] (cjc.generate/refresh false cjc.generate/all-targets))
(load-file (str (file "shader.clj")))
(case (first *command-line-args*)
  "c" (print (common "_cjc/projection.h"))
  "glsl" (print (common "_cjc/projection.glsl"))
  "native" (print (common "_cjc/endpoint.h"))
  nil (fs/with-temp-dir [dir {}]
        (assert (= (cjc.generate/outputs cjc.generate/all-targets) (cjc.generate/outputs cjc.generate/all-targets)))
        (host-tests (str dir))
        (reader-tests)
        (float-tests)
        (dependency-tests)
        (literal-binding-tests)
        (negative-tests)
        (member-tests (str dir))
        (native-call-tests (str dir))
        (native-block-tests (str dir))
        (module-tests (str dir))
        (regeneration-test (str dir))
        (native (str dir))
        (webgl-camera (str dir))
        (webgl (str dir)))
  (throw (ex-info "Usage: bb tools/cjc/check.clj [c|glsl|native]" {})))
