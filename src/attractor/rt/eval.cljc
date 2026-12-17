(ns attractor.rt.eval
  "Evaluation of model-written code (design: Model-written code). Code must
   stay inside the portable subset of attractor.rt.impl.portable.eval-subset:
   anything else is rejected before it is evaluated, with an ex-info whose
   data is {:category :subset-violation :symbol sym :message string}.
   Checkpoints are inserted at every recur, fn entry and call head, and the
   dialect's checkpoint throws the scope cancellation condition once the
   current scope is cancelled, so authored loops stop when their scope is
   closed. The checker and checkpoint placement are portable; evaluation is
   the dialect's own, so a dialect without one cannot load this front."
  (:require [attractor.rt.impl.portable.eval-subset :as subset]
            #?(:lg [attractor.rt.impl.lg.eval :as impl])))

(def implementation impl/id)

(def subset-summary
  "One paragraph for the model describing what its code may use."
  subset/subset-summary)

(defn allowed-symbols
  "Every name model code may refer to (special forms unqualified, the rest
   fully qualified)."
  []
  (subset/allowed-symbols))

(defn check
  "nil when form stays inside the subset, else its first violation."
  [form]
  (subset/check form))

(defn add-checkpoints
  "form with (check-sym) at every recur, fn entry and call head."
  [form check-sym]
  (subset/add-checkpoints form check-sym))

(defn compile-subset
  "The value of the raw form (for a fn form, the compiled fn; nothing
   authored runs). Throws the :subset-violation ex-info first when form is
   outside the subset."
  [form]
  (impl/compile-form form))

(defn read-code
  "Every form in code-string (nil reads as \"\"), as a vector. Throws ex-info
   with data {:category :read-error :message string}, keeping the reader's
   message, when the code is malformed, or when it is unbalanced or has
   input after its last complete form: nothing is silently dropped. Every
   dialect's implementation must read with read-eval disabled (#= is an
   error, as on let-go; on the JVM bind *read-eval* to false) and must not
   evaluate anything while reading."
  [code-string]
  (impl/read-code (or code-string "")))

(defn compile-code
  "code-string read with read-code and compiled as the body of (fn [env] ...);
   returns that fn. Throws the :read-error or :subset-violation ex-info
   first; nothing authored runs."
  [code-string]
  (compile-subset (list 'fn ['env] (cons 'do (read-code code-string)))))

(defn eval-subset
  "Evaluates code-string, a sequence of forms, as the body of (fn [env] ...)
   applied to env, and returns its value."
  [code-string env]
  ((compile-code code-string) env))
