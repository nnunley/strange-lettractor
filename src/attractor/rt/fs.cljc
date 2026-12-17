(ns attractor.rt.fs
  "File system front. No portable implementation exists, so only the
   dialects with a host implementation are supported."
  (:refer-clojure :exclude [slurp])
  (:require #?(:lg [attractor.rt.impl.lg.fs :as impl])))

(def implementation impl/id)
(def ls-tree impl/ls-tree)
(def slurp impl/slurp)
