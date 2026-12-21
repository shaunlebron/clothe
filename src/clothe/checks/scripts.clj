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
    (def advance (counter 0))
    (def obj {:value 5 :read (fn [self] self.value)})
    (assert (= (lua/call obj .read) 5))
    (def pair (fn [] (lua/values 10 20)))
    (def [a b] (pair))
    (assert (= (+ a b) 30))
    (def chosen (if true false (error \"eager\")))
    (assert (= chosen false))
    (doseq [[i value] (ipairs [1 2 3])]
      (assert (= i value))
      (advance value))
    (print (advance 2))"

   :py
   "(import math :as m)
    (defn scale [x [by 2]]
      (set! [value factor] [x by])
      (set! value (* value factor))
      value)
    (defn positive [items]
      (doseq [x items :when (> x 0)] (yield x)))
    (defclass Scale []
      (defn :classmethod twice [cls x] (* 2 x)))
    (def [single] [1])
    (def [[first (py/spread tail)] last] [[1 2 3] 4])
    (assert (= (Scale.twice first) (py/floor-div last 2)))
    (assert (= (py/list [x tail y tail :when (< x y)] (+ x y)) [5]))
    (assert (py/is-not (py/bind n (bit-xor 4 2)) nil))
    (assert (= (bit-shift-right (bit-or n 1) 1) 3))
    (def nums (py/list [x (positive [-1 single 3])] (scale x :by 2)))
    (def [a b] (tuple (get nums 0) (get nums 1)))
    (try
      (raise (ValueError \"expected\"))
      (catch ValueError err (print (+ a b))))"

   :js
   "(defn :export :generator positive [items]
      (doseq [x items :when (> x 0)] (yield x)))
    (defn :export :async run []
      (defn pick [{:keys [v]} & rest] (+ v (get rest 0)))
      (const pair [2 6])
      (let [a b] pair)
      (var obj {})
      (when (nil? obj.v) (set! obj.v a))
      (when (not= (pick obj b) 8) (throw (new Error \"binding\")))
      (when (not (some? (set! obj.v 0))) (throw (new Error \"assignment\")))
      (var pixels (new Uint8Array [2 6]))
      (let total 0)
      (dotimes [i (count pixels)] (set! total (+ total (get pixels i))))
      (try
        (throw (new Error \"expected\"))
        (catch err (console.log (await (Promise.resolve total))))))
    (run)"})

(defn execute [kind path]
  (let [runtime (runtimes kind)]
    (if (fs/which runtime)
      (let [result (p/shell {:shutdown p/destroy :out :string} runtime (str path))]
        (assert (= "8\n" (:out result)) [kind (:out result)]))
      (println "Skipping native execution, missing" runtime))))

(defn check! [dir]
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
                         "(defn foo [] (dotimes [i :- int 3] (run)))" "(defn bad [] (set! 3 4))"
                         "(defn bad [] (get-in x [->field]))"
                         (case kind
                           :lua "(defn bad [] (await (run)))"
                           :js "(defn bad [] (py/slice a 0 1))"
                           :py "(defn bad [] (lua/call x .read))")]
                  (not= kind :js) (conj "(defn bad [] (var n 1) n)"))]
      (assert (try (compiler/compile-source (compiler/dialect kind) bad) false
                   (catch clojure.lang.ExceptionInfo _ true))
              [kind bad]))))
