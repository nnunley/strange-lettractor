(ns attractor.rt.math
  "Math front: pow, floor and random. No portable implementation exists,
   so only the dialects with a host implementation are supported."
  (:require #?(:lg [attractor.rt.impl.lg.math :as impl])))

(def implementation impl/id)

(defn pow
  "x raised to the power y, as a double."
  [x y]
  (impl/pow x y))

(defn floor
  "The largest whole double not greater than x."
  [x]
  (impl/floor x))

(defn random
  "A double in [0,1)."
  []
  (impl/random))
