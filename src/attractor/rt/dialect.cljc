(ns attractor.rt.dialect
  "The Clojure dialect this code is running on.")

(def current
  "Keyword naming the running dialect."
  #?(:lg :lg
     :jolt :jolt
     :jank :jank
     :clj :clj))
