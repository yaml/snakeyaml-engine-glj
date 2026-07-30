;; Copyright 2026 The snakeyaml-engine-clj Contributors
;; SPDX-License-Identifier: Apache-2.0
(ns snakeyaml-engine.yamlscript
  (:require [snakeyaml-engine.core :as engine]))

(def shebang-ys #"^#!.*/env ys-0(?:\.\d+\.\d+)?\n")
(def shebang-bash #"^#!.*[/ ]bash\n+source +<\(")

(defn- mark-vector [mark]
  (when mark
    [(:line mark) (:column mark) (:index mark)]))

(defn- tag-value [tag]
  (when (and tag (not= tag ""))
    (if (re-find #"^tag:" tag)
      tag
      (if (= \! (first tag))
        (subs tag 1)
        tag))))

(defn- event-map [event]
  (let [kind (:event event)
        name (case kind
               :document-start "+DOC"
               :document-end "-DOC"
               :mapping-start "+MAP"
               :mapping-end "-MAP"
               :sequence-start "+SEQ"
               :sequence-end "-SEQ"
               :scalar "=VAL"
               :alias "=ALI"
               nil)]
    (when name
      (let [base (with-meta
                   {:+ name}
                   {:< (mark-vector (:start event))
                    :> (mark-vector (:end event))})
            base (if (:flow? event) (assoc base :flow true) base)
            base (if-let [anchor (:anchor event)]
                   (assoc base :& anchor)
                   base)
            base (if-let [tag (tag-value (:tag event))]
                   (assoc base :! tag)
                   base)]
        (case kind
          :scalar
          (let [key (case (:style event)
                      :plain :=
                      :double-quoted :$
                      :single-quoted (keyword "'")
                      :literal :|
                      :folded :>
                      :=)]
            (assoc base key (:value event)))
          :alias (assoc base :* (:alias event))
          base)))))

(defn parse
  "Parse YAML into the exact event-map contract consumed by YAMLScript."
  [yaml]
  (let [has-code-mode-shebang
        (or (re-find shebang-ys yaml)
            (re-find shebang-bash yaml))
        events (->> (engine/parse-string yaml)
                    (keep event-map)
                    rest
                    vec)
        first-event (first events)]
    (if (and first-event
             has-code-mode-shebang
             (not (and (:! first-event)
                       (re-find #"^ys-0" (:! first-event)))))
      (assoc events 0 (assoc first-event :! "ys-0"))
      events)))
