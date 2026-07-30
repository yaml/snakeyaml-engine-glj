;; Copyright 2026 The snakeyaml-engine-clj Contributors
;; SPDX-License-Identifier: Apache-2.0
(ns snakeyaml-engine.core
  (:require [snakeyaml-engine.parser :as parser]
            [snakeyaml-engine.settings :as settings]
            [snakeyaml-engine.types :as types]))

(defn- enforce-code-point-limit! [parsed limit label]
  ;; Event marks are code-point indices on every runtime. Checking document
  ;; boundaries after the eager scan avoids both UTF-16/UTF-8 length errors
  ;; and rejecting a legal multi-document stream based on its total size.
  (loop [index 0 document-start nil]
    (when (< index (parser/event-count parsed))
      (let [event (parser/event-at parsed index)
            type (aget event types/event-type)]
        (cond
          (= type types/document-start-event)
          (recur
           (inc index)
           (types/mark-index-of (aget event types/event-start-mark)))

          (= type types/document-end-event)
          (let [document-end
                (types/mark-index-of (aget event types/event-end-mark))]
            (when (and document-start
                       (> (- document-end document-start) limit))
              (throw
               (ex-info
                (str "The incoming YAML document exceeds the limit: "
                     limit " code points.")
                {:stage :scanner
                 :label label
                 :code-point-limit limit})))
            (recur (inc index) nil))

          :else
          (recur (inc index) document-start))))))

(defn- parser-events [parsed]
  (let [count (parser/event-count parsed)]
    (loop [index 0 out (transient [])]
      (if (= index count)
        (persistent! out)
        (recur (inc index)
               (conj! out (parser/event-at parsed index)))))))

(defn- event-index [event]
  (types/mark-index-of (aget event types/event-start-mark)))

(defn- merge-comments [events comments]
  (loop [events (seq events)
         comments (seq comments)
         out (transient [])]
    (cond
      (nil? events)
      (persistent! (reduce conj! out comments))

      (nil? comments)
      (persistent! (reduce conj! out events))

      (< (event-index (first comments))
         (event-index (first events)))
      (recur events (next comments) (conj! out (first comments)))

      :else
      (recur (next events) comments (conj! out (first events))))))

(defn parse-string
  "Parse a YAML string into an eager vector of engine event maps.

  Parser options are `:label`, `:parse-comments?`, `:code-point-limit`,
  `:use-marks?`, and `:version-fn`."
  ([yaml] (parse-string yaml nil))
  ([yaml options]
   (when-not (string? yaml)
     (throw (ex-info "YAML input must be a string"
                     {:stage :reader})))
   (let [{:keys [label code-point-limit use-marks? version-fn
                 parse-comments?]
          :as options} (settings/normalize options)]
     (let [result (parser/parse-string yaml version-fn parse-comments?)
           [parsed comments] (if parse-comments? result [result nil])
           _ (enforce-code-point-limit! parsed code-point-limit label)
           events (parser-events parsed)
           events (if parse-comments?
                    (merge-comments events comments)
                    events)
           count (count events)]
       (loop [index 0
              out (transient [])]
         (if (= index count)
           (persistent! out)
           (recur
            (inc index)
            (conj! out
                   (types/event->map
                    (nth events index)
                    use-marks?)))))))))
