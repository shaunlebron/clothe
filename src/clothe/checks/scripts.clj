(ns clothe.checks.scripts
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clothe.compile :as compiler]
            [clothe.spec :as spec]))

(def runtimes {:js "node" :lua "lua" :py "python3"})

(def examples
  {:lua
   "(defn counter [n]
      (local :const increment 1)
      (fn [step] (set! n (+ n (* increment step))) n))
    (assert (= (get [7] 1) 7))
    (def n 0)
    (repeat (set! n (+ n 1)) :until (>= n 2))
    (assert (= n 2))
    (def advance (counter 0))
    (def obj {:value 5 :read (fn [self] self.value)})
    (assert (= (obj:read) 5))
    (assert (= (call obj :read) 5))
    (assert (= (call obj .read obj) 5))
    (assert (= (get obj :read) obj.read))
    (defn source [] obj)
    (assert (= (-> (source) (call :read)) 5))
    (def pair (fn [] (10, 20)))
    (def [a b] (pair))
    (assert (= (+ a b) 30))
    (defn forward [] (return (pair)))
    (defn swap [flip]
      (local [x y] (1, 2))
      (local :const [i j] (x, y))
      (set! [x y] (j, i))
      (if flip (x, y) (return i, j)))
    (set! [a b] (forward))
    (assert (and (= a 10) (= b 20)))
    (set! [a b] (swap true))
    (assert (and (= a 2) (= b 1)))
    (set! [a b] (swap false))
    (assert (and (= a 1) (= b 2)))
    (def chosen (if true false (error \"eager\")))
    (assert (= chosen false))
    (doseq [[i value] (ipairs [1 2 3])]
      (assert (= i value))
      (advance value))
    (print (advance 2))"

   :py
   "(import math :as m)
    (defn pair [x y] (return x, y))
    (assert (= (pair 1 2) (1, 2)))
    (defn scale [x [by 2]]
      (set! [value factor] [x by])
      (set! value (* value factor))
      value)
    (defn positive [items]
      (doseq [x items :when (> x 0)] (yield x)))
    (defclass Scale []
      (defn :classmethod twice [cls x] (* 2 x)))
    (def [single] [1])
    (def [[first *tail] last] [[1 2 3] 4])
    (import asyncio)
    (defn :async pages []
      (yield [1 2])
      (yield [3]))
    (defn :async items [row]
      (doseq [n row] (yield n)))
    (defn :async collect []
      (assert (= (for :list [row [[1] [2]] :async n (items row)] n) [1 2]))
      (assert (= (for :dict [:async row (pages) :when row :async n (items row)]
                   {n (* n n)}) {1 1 2 4 3 9}))
      (defn :async flatten [rows]
        (for :list [:async row rows n row :when (> n 1)] n))
      (await (flatten (for [:async page (pages)] page))))
    (assert (= (asyncio.run (collect)) [2 3]))
    (defn forward [f *args **opts] (f *args **opts))
    (def opts {:by 3})
    (def args [2])
    (assert (= (forward scale *args **opts) 6))
    (assert (= (forward scale #*[2] #**{:by 3}) 6))
    (assert (= (max #*(for [x tail] (* x 2))) 6))
    (assert (= {#**(dict :x 1) :y 2} {:x 1 :y 2}))
    (assert (= {**opts :by 4} {:by 4}))
    (def [head *rest] [first *tail])
    (assert (= rest tail))
    (assert (= (list (for [x rest] (* x x))) [4 9]))
    (assert (= (for :list [x rest :when (> x 1) y rest :when (< x y)] (+ x y)) [5]))
    (assert (= (for :set [x rest] x) (set tail)))
    (assert (= (for :dict [[x *ys] [[1 2 3]]] {x ys}) {1 [2 3]}))
    (def xs [0 1 2 3 4])
    (def stop 4)
    (assert (= (get xs #[1:stop:2]) [1 3]))
    (assert (= (get-in xs [#[1:] #[::-1]]) [4 3 2 1]))
    (assert (= (get xs #[(inc 0) : (- stop 1)]) [1 2]))
    (assert (= (get xs #[:]) xs))
    (def lookup {(tuple 1) 42})
    (assert (= (get lookup #[1,]) 42))
    (assert (= (get lookup (1,)) 42))
    (assert (= () (tuple)))
    (set! xs #[1:4] [7])
    (assert (= xs [0 7 4]))
    (assert (= (for :list [(get xs #[:]) [[1 2] [3 4]]] (sum xs)) [3 7]))
    (assert (= xs [3 4]))
    (def obj (Scale))
    (def cells [[0]])
    (assert (= (for :list [obj.x tail] obj.x) [2 3]))
    (assert (= obj.x 3))
    (assert (= (for :list [(get-in cells [0 0]) tail] (get-in cells [0 0])) [2 3]))
    (assert (= cells [[3]]))
    (doseq [[obj.x [(get cells 0) *obj.more]] [[4 [5 6 7]]]] (assert (= obj.x 4)))
    (assert (= cells [5]))
    (assert (= obj.more [6 7]))
    (assert (= (Scale.twice first) (py/floor-div last 2)))
    (assert (= (py/list [x tail y tail :when (< x y)] (+ x y)) [5]))
    (assert (py/is-not (py/bind n (bit-xor 4 2)) nil))
    (assert (= (bit-shift-right (bit-or n 1) 1) 3))
    (def nums (py/list [x (positive [-1 single 3])] (scale x :by 2)))
    (def [a b] ((get nums 0), (get nums 1)))
    (try
      (raise (ValueError \"expected\"))
      (catch ValueError err (print (+ a b))))"

   :js
   "(defn :export :generator positive [items]
      (doseq [x items :when (> x 0)] (yield x)))
    (defn :export :async run []
      (defn pick [{v} ...rest] (+ v (get rest 0)))
      (let n 0)
      (defn once [ok]
        (if ok (do (set! n (+ n 1)) :while false) (do (set! n 0) 3)))
      (when (or (not= (once false) 3) (some? (once true)) (not= n 1))
        (throw (new Error \"post-test loop\")))
      (const pair [2 6])
      (const sparse [2, , 6, ,])
      (let [lo, , hi] sparse)
      (when (or (not= sparse.length 4) (not= (+ lo hi) 8) (sparse.hasOwnProperty 1))
        (throw (new Error \"array holes\")))
      (let [a b] pair)
      (const key \"x\")
      (const data {:x a :y b :keys [a b] :items [a b]})
      (const {[key] left :items [head ...tail] ...others} data)
      (const {:keys [first second]} data)
      (const copy {left head ...others [key] first :items [head ...tail]})
      (when (or (not= copy.left 2) (not= copy.x 2) (not= copy.y 6)
                (not= second 6) (not= (get copy.items 1) 6))
        (throw (new Error \"object fields\")))
      (set! {:x b :y a} data)
      (when (or (not= a 6) (not= b 2)) (throw (new Error \"assignment pattern\")))
      (set! [a b] pair)
      (doseq [{:items [x y]} [data]]
        (when (not= (+ x y) 8) (throw (new Error \"loop pattern\"))))
      (var obj {})
      (when (nil? obj.v) (set! obj.v a))
      (when (not= (pick obj b) 8) (throw (new Error \"binding\")))
      (when (not (some? (set! obj.v 0))) (throw (new Error \"assignment\")))
      (var pixels (new Uint8Array [2 6]))
      (let total 0)
      (dotimes [i (count pixels)] (set! total (+ total (get pixels i))))
      (try
        (throw (new Error \"expected\"))
        (catch {message}
          (when (not= message \"expected\") (throw (new Error \"catch pattern\")))
          (console.log (await (Promise.resolve total))))))
    (run)"})

(defn execute [kind path]
  (let [runtime (runtimes kind)]
    (if (fs/which runtime)
      (let [result (p/shell {:shutdown p/destroy :out :string} runtime (str path))]
        (assert (= "8\n" (:out result)) [kind (:out result)]))
      (println "Skipping native execution, missing" runtime))))

(defn object-tests []
  (let [source "(def item #?(:js {x y z} :py {x y} :lua {x y}))"
        emit #(compiler/compile-source (compiler/dialect %1) %2)]
    (assert (= "let item = { x, y, z };\n" (emit :js source)))
    (assert (= "let item = { a: 1, b: 2, \"c\": 3, [key]: 4, value };\n"
               (emit :js "(def item {:a 1 :b 2 \"c\" 3 [key] 4 value})")))
    (assert (= "let a = [1, , 3];\n"
               (emit :js "#?(:js (def a [1, , 3]) :cs (defclass X [xs: [int,,]]))")
               (emit :js "(def a [1,,3,])")))
    (assert (= "let a = [, ,];\n" (emit :js "(def a [,,])")))
    (assert (= "item = {x: y}\n" (emit :py source)))
    (assert (= "local item = {[x] = y}\n" (emit :lua source)))
    (doseq [kind [:py :lua]]
      (assert (try (emit kind "(def item {x y z})") false
                   (catch clojure.lang.ExceptionInfo _ true))))
    (doseq [[form js] [["{x y}" "{ x, y }"]
                       ["{:x left}" "{ x: left }"]
                       ["{a b :c d}" "{ a, b, c: d }"]
                       ["[head ...tail]" "[head, ...tail]"]
                       ["[, second]" "[, second]"]
                       ["[x, , z]" "[x, , z]"]
                       ["[x, ,]" "[x, ,]"]
                       ["{x ...others}" "{ x, ...others }"]
                       ["{[key] value}" "{ [key]: value }"]
                       ["{:pos [x {y}]}" "{ pos: [x, { y }] }"]]]
      (assert (= (str "let " js " = data;\nlet copy = " js ";\n")
                 (emit :js (str "(def " form " data) (def copy " form ")")))
              form))
    (doseq [code ["(def {x = 0} data)"
                  "(defn f [] (const [x = 0] data))"
                  "(defn f [{:pos [(set! x 0)]}] x)"
                  "(defn f [] (set! {:x (= left 0)} data))"
                  "(doseq [{x = 0} rows] (visit x))"
                  "(try (run) (catch {message = nil} (log message)))"]]
      (assert (try (emit :js code) false
                   (catch clojure.lang.ExceptionInfo e
                     (.startsWith (ex-message e) "Destructuring defaults are unsupported")))
              code))
    (assert (= "let { [(a === b)]: x } = data;\nlet copy = { ok: (a === b), xs: [(x = 0)] };\n"
               (emit :js "(def {[(= a b)] x} data) (def copy {:ok (= a b) :xs [(set! x 0)]})")))
    (doseq [pattern ["{:x}" "{[] x}" "{[a b] x}" "[...]" "{...}"]]
      (assert (try (emit :js (str "(defn f [] (const " pattern " data))")) false
                   (catch clojure.lang.ExceptionInfo _ true))
              pattern))))

(defn python-tests []
  (let [emit #(compiler/compile-source (compiler/dialect :py) %)
        branches "#?(:c *p :py [*p **opts])"]
    (assert (= '[(deref p)] (compiler/read-forms branches :c)))
    (assert (= '[[(py/spread p) (py/kwargs opts)]] (compiler/read-forms branches :py)))
    (assert (= "f(*obj.some_args, **obj.options)\n" (emit "(f *obj.some-args **obj.options)")))
    (assert (= "f(*items(), **options())\n" (emit "(f #*(items) #**(options))")))
    (assert (= "draw((x, y), color)\n" (emit "(draw (x, y), color)")))
    (assert (= "((x,), (f(a, b), g()), ())\n" (emit "((x,), ((f a, b), (g)), ())")))
    (assert (= "(f, x)\n" (emit "(f, x)")))
    (doseq [[index expected] [["1:4" "1:4"] [":4" ":4"] ["1:" "1:"] [":" ":"]
                              ["::" "::"] ["::-1" "::-1"] ["lo:hi:step-size" "lo:hi:step_size"]
                              [":end" ":end"] ["1:4 : 0" "1:4, :, 0"]
                              ["i," "i,"] ["1:4, :" "1:4, :"] ["i,j," "i, j,"]
                              [":, (inc i)" ":, (i + 1)"] [": (inc i)" ":(i + 1)"]
                              ["(inc i) :, : (inc j)" "(i + 1):, :(j + 1)"]
                              ["(f a, b), :" "f(a, b), :"] ["(get ys #[i,]), j" "ys[i,], j"]
                              ["\"a:b\"" "\"a:b\""] [": (count xs)" ":len(xs)"]]]
      (assert (= (str "xs[" expected "]\n") (emit (str "(get xs #[" index "])"))) index))
    (assert (= "xs[\"end\"]\n" (emit "(get xs :end)")))
    (assert (= "xs[1:4]\n" (emit "(py/slice xs 1 4)")))
    (assert (= "(*row for row in rows)\n" (emit "(for [row rows] *row)")))
    (assert (= "{*row for row in rows}\n" (emit "(for :set [row rows] *row)")))
    (assert (= "(f() * x)\n" (emit "(*(f) x)")))
    (doseq [code ["(f #&(x))" "(f (py/spread xs))" "(f (py/kwargs opts))" "#*"
                  "(get x #[])" "(get x #[1:2:3:4])" "(get x #[:::])" "(def x #[1:2])"
                  "(get x #[,])" "(get x #[,i])" "(get x #[i,,j])"
                  "(,)" "(,x)" "(x,, y)"
                  "(for :dict [x xs] x x)" "(for :dict [x xs] {})"
                  "(for :dict [x xs] {x 1 y 2})" "(for :dict [x xs] {**x})"
                  "(for :dict [x xs] *x)" "(for :list [x xs] **x)"
                  "(for :async [x xs] x)" "(for [:async] x)" "(for [:async x] x)"
                  "(for [x xs :async] x)" "(for [:async :when x] x)"
                  "(for [:async :async x xs] x)" "(for :other [x xs] x)" "(for [:when x] x)"
                  "(for [(+ x 1) xs] x)" "(for [[x (f)] xs] x)" "(doseq [42 xs] (f))"
                  "(def [*a *b] xs)" "(def [**opts] xs)" "(def x {**opts :key})"]]
      (assert (try (emit code) false (catch clojure.lang.ExceptionInfo _ true)) code))))

(defn result-tests []
  (let [lua #(compiler/compile-source (compiler/dialect :lua) %)
        py #(compiler/compile-source (compiler/dialect :py) %)
        source "#?(:lua (defn pair [] (x, y)) :py (defn pair [] (x, y)))"]
    (assert (= "local function pair()\n  return x, y\nend\n" (lua source)))
    (assert (= "def pair():\n  return (x, y)\n" (py source)))
    (assert (= "local a, b = nil, nil\n" (lua "(def [a b] (nil, nil))")))
    (assert (= "return f(x, y), g(), z\n" (lua "(return (f x, y), (g), z)")))
    (assert (= "return x, y\n" (py "(return x, y)")))
    (assert (= "return (x, y)\n" (py "(return (x, y))")))
    (assert (= "return (x,)\n" (py "(return x,)")))
    (doseq [emit [lua py]
            code ["(return x y)" "(return x,, y)" "(return x, y z)"]]
      (assert (try (emit code) false (catch clojure.lang.ExceptionInfo _ true)) code))
    (doseq [code ["(lua/values a b)" "(f (x, y))" "(def a (x, y))" "(return x,)"
                  "(defn bad [] (x,))" "(defn bad [] (a, b) 1)"]]
      (assert (try (lua code) false (catch clojure.lang.ExceptionInfo _ true)) code))))

(defn check! [dir]
  (result-tests)
  (python-tests)
  (object-tests)
  (let [dest (fs/create-dirs (fs/path dir "scripts"))
        source (fs/file spec/root "test/scripts.clo")]
    (spit (fs/file dest "package.json") "{\"type\":\"module\"}")
    (compiler/compile! source dest #{})
    (compiler/compile! source dest #{"--check"})
    (doseq [[kind code] examples]
      (let [suffix (str "." (name kind))
            file (fs/file dest (str "example" suffix))]
        (execute kind (fs/path dest (str "scripts" suffix)))
        (spit file (compiler/compile-source (compiler/dialect kind) code))
        (execute kind file)))
    (doseq [kind (keys runtimes)
            bad (cond-> ["(var n 1)"
                         "(defn foo [x] (let [a x] (visit a) a))" "(defn foo [] (doseq [x] (run)))"
                         "(defn foo [] (dotimes [i: int 3] (run)))" "(defn bad [] (set! 3 4))"
                         "(defn bad [] (get-in x [->field]))"
                         (case kind
                           :lua "(defn bad [] (await (run)))"
                           :js "(defn bad [] (py/slice a 0 1))"
                           :py "(defn bad [] (lua/call x .read))")]
                  (not= kind :js) (conj "(defn bad [] (var n 1) n)"))]
      (assert (try (compiler/compile-source (compiler/dialect kind) bad) false
                   (catch clojure.lang.ExceptionInfo _ true))
              [kind bad]))))
