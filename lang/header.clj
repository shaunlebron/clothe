(ns clothe.header
  (:require [clothe.objcpp :as objcpp]
            [clothe.output :as output]
            [clojure.string :as str]))

(defn standalone [code {:keys [guard source]}]
  (if guard
    (do
      (when-not (and (string? guard) (re-matches #"[A-Za-z_]\w*" guard))
        (throw (ex-info "Invalid C header guard" {:source source})))
      (str output/header-banner "#ifndef " guard "\n#define " guard "\n" code "\n#endif\n"))
    (str output/banner "#pragma once\n" code)))

(defn previous-output? [old {:keys [guard origin]}]
  (and guard (str/starts-with? old (str "#ifndef " guard "\n"))
       (str/includes? old (str "BEGIN GENERATED from " origin))))

(assoc objcpp/dialect :id :h :constructors? false :previous-section nil
       :guard? true :standalone standalone :previous-output? previous-output?)
