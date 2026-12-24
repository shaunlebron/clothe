(ns clothe.objcpp
  (:require [clothe.cpp :as cpp]
            [clothe.objc :as objc]))

(def dialect (assoc (objc/with-objc cpp/dialect 'objc/block) :id :mm))

dialect
