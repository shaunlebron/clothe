(ns clothe.objcpp
  (:require [clothe.cpp :as cpp]
            [clothe.objc :as objc]))

(assoc (objc/with-objc cpp/dialect) :id :mm)
