(ns conformance.scope-test
  "Scope contract items 1-4 and 6 through attractor.rt.scope. A cancelled
   caller is always a scope/future: the test thread opens and closes its own
   scopes, which leaves its ambient scope uncancelled. Future results are read
   with a timed deref, because a throw inside a future is swallowed."
  (:require [clojure.test :refer [deftest is]]
            [attractor.rt.error :as err]
            [attractor.rt.scope :as scope]
            [attractor.rt.wait :as wait]))

(def ^:dynamic *conveyed* nil)

(defn- sleep-outcome [ms]
  (err/try* (scope/sleep ms) :slept (catch :cancelled _ :cancelled)))

(defn in-cancelled-scope
  "Runs (f) in a scope/future of a fresh scope that the test thread closes
   50 ms after the future starts; returns f's value, or :none when f threw or
   did not finish."
  [f]
  (let [scope (scope/open) started (promise) out (promise)]
    (try
      (scope/future (deliver started true) (deliver out (f)))
      (wait/deref started 3000 :none)
      (scope/sleep 50)
      (finally (scope/close! scope 0)))
    (wait/deref out 3000 :none)))

(deftest future-inherits-ambient-scope
  (is (= :cancelled (in-cancelled-scope #(sleep-outcome 5000))))
  (is (false? (scope/cancelled?)) "closing restores the opener's scope"))

(deftest close-cancels-descendants-and-joins
  (let [scope (scope/open) started (promise) grandchild (promise) finished (atom 0)]
    (try
      (scope/future
        (scope/future (deliver started true)
                      (deliver grandchild (sleep-outcome 5000))
                      (swap! finished inc))
        (sleep-outcome 5000)
        (swap! finished inc))
      (is (true? (wait/deref started 3000 :none)) "the grandchild started before close!")
      (is (pos? (scope/live scope)))
      (finally (scope/close! scope 0)))
    (is (= 0 (scope/live scope)))
    (is (= 2 @finished) "close! returns only after every task finished")
    (is (= :cancelled (wait/deref grandchild 1000 :none)))))

(deftest cancelled-is-sticky
  ;; The first read happens before the test thread may close the scope.
  (let [scope (scope/open) read-before (promise) out (promise)]
    (try
      (scope/future
        (let [before (scope/cancelled?)]
          (deliver read-before true)
          (sleep-outcome 5000)
          (deliver out [before (scope/cancelled?) (scope/cancelled?)
                        (do (sleep-outcome 10) (scope/cancelled?))])))
      (wait/deref read-before 3000 :none)
      (finally (scope/close! scope 0)))
    (is (= [false true true true] (wait/deref out 3000 :none)))))

(deftest sleep-throws-cancelled
  (is (= :cancelled (in-cancelled-scope
                      #(err/try* (scope/sleep 5000) :slept
                                 (catch :cancelled e :cancelled)
                                 (catch :all e :all))))))

(deftest all-catches-cancellation-errors-does-not
  (is (= :all (in-cancelled-scope
                #(err/try* (err/try* (scope/sleep 2000) (catch :all _ :all))
                           (catch :all _ :propagated)))))
  (is (= :propagated (in-cancelled-scope
                       #(err/try* (err/try* (scope/sleep 2000) (catch :errors _ :errors))
                                  (catch :all _ :propagated))))))

(deftest sleep-returns-nil-when-not-cancelled
  (is (nil? (scope/sleep 1))))

(deftest bound-fn-conveys-bindings
  (let [f (binding [*conveyed* :bound] (scope/bound-fn* (fn [] *conveyed*)))]
    (is (= :bound (f)))
    (is (= :bound (wait/deref (scope/future (f)) 1000 :none)))))
