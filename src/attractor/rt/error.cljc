(ns attractor.rt.error
  "Error front. try* is try with catch classes :all (everything thrown),
   :errors (errors only) and :cancelled (the scope cancellation condition) in
   place of a host class; other catch classes, finally and a missing catch
   pass through unchanged."
  (:require #?(:lg [attractor.rt.impl.lg.error :as impl])))

(def implementation impl/id)

(defmacro try*
  "Like try, with (catch :all e ...), (catch :errors e ...) and
   (catch :cancelled e ...) clauses."
  [& forms]
  (impl/rewrite-try forms))

(defmacro thrown-any?
  "True iff evaluating body throws anything; false otherwise."
  [& body]
  `(try* (do ~@body) false (catch :all e# true)))

(defn cancelled?
  "True when x is the runtime's cancellation throwable."
  [x]
  (impl/cancelled? x))
