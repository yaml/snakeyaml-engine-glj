;; Derived from go-yaml internal/libyaml/parser.go.
;; Copyright 2006-2010 Kirill Simonov
;; Copyright 2011-2019 Canonical Ltd
;; Copyright 2025 The go-yaml Project Contributors
;; SPDX-License-Identifier: Apache-2.0 AND MIT
(ns snakeyaml-engine.parser
  (:require [snakeyaml-engine.scanner :as scanner]
            [snakeyaml-engine.types :as types]))

;; Parser layout.
(def tokens-slot 0)
(def index-slot 1)
(def events-slot 2)
(def event-count-slot 3)
(def tag-directives-slot 4)
(def depth-slot 5)
(def version-fn-slot 6)

(def initial-event-capacity 32)
(def max-depth 10000)

(def default-tag-directives
  {"!" "!"
   "!!" "tag:yaml.org,2002:"})

(defn- make-parser [tokens version-fn]
  (object-array
   [tokens
    0
    (object-array initial-event-capacity)
    0
    default-tag-directives
    0
    version-fn]))

(defn- current-token [parser]
  (let [index (aget parser index-slot)
        tokens (aget parser tokens-slot)]
    (when (< index (clojure.core/count tokens))
      (aget tokens index))))

(defn- token-type [parser]
  (when-let [token (current-token parser)]
    (aget token types/token-type)))

(defn- skip-token! [parser]
  (aset parser index-slot (inc (aget parser index-slot))))

(defn- parser-error
  ([parser message]
   (parser-error parser nil nil message))
  ([parser context context-mark message]
   (let [token (current-token parser)
         problem-mark (when token (aget token types/token-start-mark))]
     (throw
      (ex-info message
               (cond-> {:stage :parser
                        :mark problem-mark}
                 context (assoc :context context
                                :context-mark context-mark)))))))

(defn- ensure-event-capacity! [parser]
  (let [events (aget parser events-slot)
        count (aget parser event-count-slot)]
    (when (= count (clojure.core/count events))
      (let [grown (object-array (* 2 count))]
        (loop [i 0]
          (when (< i count)
            (aset grown i (aget events i))
            (recur (inc i))))
        (aset parser events-slot grown)))))

(defn- emit! [parser event]
  (ensure-event-capacity! parser)
  (let [count (aget parser event-count-slot)]
    (aset (aget parser events-slot) count event)
    (aset parser event-count-slot (inc count)))
  event)

(defn events [parser]
  (let [count (aget parser event-count-slot)]
    (loop [i 0 out (transient [])]
      (if (= i count)
        (persistent! out)
        (recur (inc i)
               (conj! out (aget (aget parser events-slot) i)))))))

(defn event-count [parser]
  (aget parser event-count-slot))

(defn event-at [parser index]
  (when (< index (aget parser event-count-slot))
    (aget (aget parser events-slot) index)))

(defn- enter-node! [parser]
  (let [depth (inc (aget parser depth-slot))]
    (when (> depth max-depth)
      (parser-error parser "maximum YAML nesting depth exceeded"))
    (aset parser depth-slot depth)))

(defn- leave-node! [parser]
  (aset parser depth-slot (dec (aget parser depth-slot))))

(defn- empty-scalar! [parser mark]
  (emit! parser
         (types/event types/scalar-event mark mark
                      nil nil "" true types/plain-style)))

(defn- resolve-tag [parser handle suffix tag-mark]
  (if (empty? handle)
    suffix
    (if-let [prefix (get (aget parser tag-directives-slot) handle)]
      (str prefix suffix)
      (parser-error parser
                    "while parsing a node"
                    tag-mark
                    "found undefined tag handle"))))

(declare parse-node!)

(defn- parse-indentless-sequence! [parser start anchor tag implicit]
  (emit! parser
         (types/event types/sequence-start-event start start
                      anchor tag nil implicit types/block-sequence-style))
  (loop []
    (when (= (token-type parser) types/block-entry-token)
      (let [entry (current-token parser)
            empty-mark (aget entry types/token-end-mark)]
        (skip-token! parser)
        (if (contains? #{types/block-entry-token
                         types/key-token
                         types/value-token
                         types/block-end-token}
                       (token-type parser))
          (empty-scalar! parser empty-mark)
          (parse-node! parser true false))
        (recur))))
  (let [token (current-token parser)
        at (if token
             (aget token types/token-start-mark)
             start)]
    (emit! parser (types/event types/sequence-end-event at at))))

(defn- parse-block-sequence! [parser start anchor tag implicit]
  (let [open (current-token parser)]
    (skip-token! parser)
    (emit! parser
           (types/event types/sequence-start-event
                        start (aget open types/token-end-mark)
                        anchor tag nil implicit types/block-sequence-style)))
  (loop []
    (case (token-type parser)
      14
      (let [entry (current-token parser)
            empty-mark (aget entry types/token-end-mark)]
        (skip-token! parser)
        (if (contains? #{types/block-entry-token types/block-end-token}
                       (token-type parser))
          (empty-scalar! parser empty-mark)
          (parse-node! parser true false))
        (recur))

      9
      (let [close (current-token parser)]
        (skip-token! parser)
        (emit! parser
               (types/event types/sequence-end-event
                            (aget close types/token-start-mark)
                            (aget close types/token-end-mark))))

      (parser-error parser
                    "did not find expected '-' indicator"))))

(defn- mapping-node-present? [type]
  (not (contains? #{types/key-token
                    types/value-token
                    types/block-end-token}
                  type)))

(defn- parse-block-mapping! [parser start anchor tag implicit]
  (let [open (current-token parser)]
    (skip-token! parser)
    (emit! parser
           (types/event types/mapping-start-event
                        start (aget open types/token-end-mark)
                        anchor tag nil implicit types/block-mapping-style)))
  (loop []
    (case (token-type parser)
      16
      (let [key-token (current-token parser)
            empty-key-mark (aget key-token types/token-end-mark)]
        (skip-token! parser)
        (if (mapping-node-present? (token-type parser))
          (parse-node! parser true true)
          (empty-scalar! parser empty-key-mark))
        (if (= (token-type parser) types/value-token)
          (let [value-token (current-token parser)
                empty-value-mark (aget value-token types/token-end-mark)]
            (skip-token! parser)
            (if (mapping-node-present? (token-type parser))
              (parse-node! parser true true)
              (empty-scalar! parser empty-value-mark)))
          (let [token (current-token parser)
                at (if token
                     (aget token types/token-start-mark)
                     empty-key-mark)]
            (empty-scalar! parser at)))
        (recur))

      9
      (let [close (current-token parser)]
        (skip-token! parser)
        (emit! parser
               (types/event types/mapping-end-event
                            (aget close types/token-start-mark)
                            (aget close types/token-end-mark))))

      (parser-error parser "did not find expected key"))))

(defn- flow-boundary? [type end-type]
  (or (= type types/flow-entry-token)
      (= type end-type)))

(defn- parse-flow-pair! [parser end-type]
  (let [at (aget (current-token parser) types/token-start-mark)]
    (emit! parser
           (types/event types/mapping-start-event at at
                        nil nil nil true types/flow-mapping-style))
    (when (= (token-type parser) types/key-token)
      (skip-token! parser))
    (if (or (= (token-type parser) types/value-token)
            (flow-boundary? (token-type parser) end-type))
      (empty-scalar! parser
                     (aget (current-token parser) types/token-start-mark))
      (parse-node! parser false false))
    (if (= (token-type parser) types/value-token)
      (let [value-token (current-token parser)]
        (skip-token! parser)
        (if (flow-boundary? (token-type parser) end-type)
          (empty-scalar! parser
                         (aget value-token types/token-end-mark))
          (parse-node! parser false false)))
      (empty-scalar! parser
                     (aget (current-token parser) types/token-start-mark)))
    (let [token (current-token parser)
          end (aget token types/token-start-mark)]
      (emit! parser (types/event types/mapping-end-event end end)))))

(defn- parse-flow-sequence! [parser start anchor tag implicit]
  (let [open (current-token parser)]
    (skip-token! parser)
    (emit! parser
           (types/event types/sequence-start-event
                        start (aget open types/token-end-mark)
                        anchor tag nil implicit types/flow-sequence-style)))
  (loop [first true]
    (if (= (token-type parser) types/flow-sequence-end-token)
      (let [close (current-token parser)]
        (skip-token! parser)
        (emit! parser
               (types/event types/sequence-end-event
                            (aget close types/token-start-mark)
                            (aget close types/token-end-mark))))
      (do
        (when-not first
          (if (= (token-type parser) types/flow-entry-token)
            (skip-token! parser)
            (parser-error parser "did not find expected ',' or ']'")))
        ;; A trailing comma is legal in a flow collection.
        (when-not (= (token-type parser) types/flow-sequence-end-token)
          (if (= (token-type parser) types/key-token)
            (parse-flow-pair! parser types/flow-sequence-end-token)
            (parse-node! parser false false)))
        (recur false)))))

(defn- parse-flow-mapping-entry! [parser]
  (if (= (token-type parser) types/key-token)
    (do
      (skip-token! parser)
      (if (or (= (token-type parser) types/value-token)
              (flow-boundary? (token-type parser)
                              types/flow-mapping-end-token))
        (empty-scalar! parser
                       (aget (current-token parser) types/token-start-mark))
        (parse-node! parser false false))
      (if (= (token-type parser) types/value-token)
        (let [value-token (current-token parser)]
          (skip-token! parser)
          (if (flow-boundary? (token-type parser)
                              types/flow-mapping-end-token)
            (empty-scalar! parser
                           (aget value-token types/token-end-mark))
            (parse-node! parser false false)))
        (empty-scalar! parser
                       (aget (current-token parser) types/token-start-mark))))
    (do
      (parse-node! parser false false)
      (empty-scalar! parser
                     (aget (current-token parser) types/token-start-mark)))))

(defn- parse-flow-mapping! [parser start anchor tag implicit]
  (let [open (current-token parser)]
    (skip-token! parser)
    (emit! parser
           (types/event types/mapping-start-event
                        start (aget open types/token-end-mark)
                        anchor tag nil implicit types/flow-mapping-style)))
  (loop [first true]
    (if (= (token-type parser) types/flow-mapping-end-token)
      (let [close (current-token parser)]
        (skip-token! parser)
        (emit! parser
               (types/event types/mapping-end-event
                            (aget close types/token-start-mark)
                            (aget close types/token-end-mark))))
      (do
        (when-not first
          (if (= (token-type parser) types/flow-entry-token)
            (skip-token! parser)
            (parser-error parser "did not find expected ',' or '}'")))
        ;; A trailing comma is legal in a flow collection.
        (when-not (= (token-type parser) types/flow-mapping-end-token)
          (parse-flow-mapping-entry! parser))
        (recur false)))))

(defn- parse-properties! [parser]
  (loop [anchor nil
         tag nil
         tag-mark nil
         start nil
         end nil
         count 0]
    (let [token (current-token parser)
          type (token-type parser)]
      (cond
        (and (< count 2) (= type types/anchor-token) (nil? anchor))
        (do
          (skip-token! parser)
          (recur (aget token types/token-value)
                 tag tag-mark
                 (or start (aget token types/token-start-mark))
                 (aget token types/token-end-mark)
                 (inc count)))

        (and (< count 2) (= type types/tag-token) (nil? tag))
        (let [resolved (resolve-tag
                        parser
                        (aget token types/token-value)
                        (aget token types/token-suffix)
                        (aget token types/token-start-mark))]
          (skip-token! parser)
          (recur anchor resolved (aget token types/token-start-mark)
                 (or start (aget token types/token-start-mark))
                 (aget token types/token-end-mark)
                 (inc count)))

        :else
        {:anchor anchor
         :tag tag
         :start start
         :end end}))))

(defn- parse-node! [parser block? indentless?]
  (enter-node! parser)
  (let [token (current-token parser)]
    (when-not token
      (parser-error parser "unexpected end of token stream"))
    (if (= (aget token types/token-type) types/alias-token)
      (do
        (skip-token! parser)
        (emit! parser
               (types/event types/alias-event
                            (aget token types/token-start-mark)
                            (aget token types/token-end-mark)
                            (aget token types/token-value)
                            nil nil true types/any-style)))
      (let [{:keys [anchor tag start end]} (parse-properties! parser)
            token (current-token parser)
            type (token-type parser)
            start (or start (aget token types/token-start-mark))
            implicit (nil? tag)]
        (cond
          (and indentless? (= type types/block-entry-token))
          (parse-indentless-sequence! parser start anchor tag implicit)

          (= type types/scalar-token)
          (do
            (skip-token! parser)
            (emit! parser
                   (types/event types/scalar-event
                                start
                                (aget token types/token-end-mark)
                                anchor tag
                                (aget token types/token-value)
                                (or (and (nil? tag)
                                         (= (aget token types/token-style)
                                            types/plain-style))
                                    (= tag "!"))
                                (aget token types/token-style))))

          (= type types/flow-sequence-start-token)
          (parse-flow-sequence! parser start anchor tag implicit)

          (= type types/flow-mapping-start-token)
          (parse-flow-mapping! parser start anchor tag implicit)

          (and block? (= type types/block-sequence-start-token))
          (parse-block-sequence! parser start anchor tag implicit)

          (and block? (= type types/block-mapping-start-token))
          (parse-block-mapping! parser start anchor tag implicit)

          (or anchor tag)
          (emit! parser
                 (types/event types/scalar-event
                              start end anchor tag "" implicit
                              types/plain-style))

          :else
          (parser-error parser
                        (if block?
                          "did not find expected node content"
                          "did not find expected flow node content"))))))
  (leave-node! parser))

(defn- process-directives! [parser]
  (loop [version nil
         directives {}
         seen-version false]
    (let [token (current-token parser)
          type (token-type parser)]
      (cond
        (= type types/version-directive-token)
        (do
          (when seen-version
            (parser-error parser "found duplicate %YAML directive"))
          (let [major (aget token types/token-major)
                minor (aget token types/token-minor)
                checked
                (try
                  ((aget parser version-fn-slot) [major minor])
                  (catch #?(:clj Exception :glj go/any) error
                    (parser-error
                     parser
                     (or #?(:clj (.getMessage error)
                            :glj (str error))
                         "found incompatible YAML document"))))]
            (skip-token! parser)
            (recur checked directives true)))

        (= type types/tag-directive-token)
        (let [handle (aget token types/token-value)
              prefix (aget token types/token-prefix)]
          (when (contains? directives handle)
            (parser-error parser "found duplicate %TAG directive"))
          (skip-token! parser)
          (recur version (assoc directives handle prefix) seen-version))

        :else
        (do
          ;; Document directives take precedence over the built-in handles.
          ;; Keeping them separate while scanning also permits a document to
          ;; redefine ! or !!, as libyaml/go-yaml does.
          (aset parser tag-directives-slot
                (merge default-tag-directives directives))
          version)))))

(defn- document-boundary? [type]
  (contains? #{types/version-directive-token
               types/tag-directive-token
               types/document-start-token
               types/document-end-token
               types/stream-end-token}
             type))

(defn- parse-document! [parser implicit?]
  (loop []
    (when (= (token-type parser) types/document-end-token)
      (skip-token! parser)
      (recur)))
  (let [type (token-type parser)]
    (if (and implicit? (not (document-boundary? type)))
      (let [token (current-token parser)
            at (aget token types/token-start-mark)]
        (aset parser tag-directives-slot default-tag-directives)
        (emit! parser (types/event types/document-start-event at at))
        (parse-node! parser true false)
        (let [next (current-token parser)
              explicit (= (token-type parser) types/document-end-token)
              start (aget next types/token-start-mark)
              end (if explicit
                    (aget next types/token-end-mark)
                    start)]
          (when explicit
            (skip-token! parser))
          (emit! parser
                 (types/event types/document-end-event
                              start end nil nil nil
                              (not explicit) types/any-style))))
      (when-not (= type types/stream-end-token)
        (let [first (current-token parser)
              start (aget first types/token-start-mark)
              version (process-directives! parser)]
          (when-not (= (token-type parser) types/document-start-token)
            (parser-error parser "did not find expected <document start>"))
          (let [open (current-token parser)
                event (types/event types/document-start-event
                                   start (aget open types/token-end-mark)
                                   nil nil nil false types/any-style)]
            (when version
              (aset event types/event-version version))
            (skip-token! parser)
            (emit! parser event))
          (if (document-boundary? (token-type parser))
            (empty-scalar!
             parser
             (aget (current-token parser) types/token-start-mark))
            (parse-node! parser true false))
          (let [token (current-token parser)
                explicit (= (token-type parser) types/document-end-token)
                start (aget token types/token-start-mark)
                end (if explicit
                      (aget token types/token-end-mark)
                      start)]
            (when explicit (skip-token! parser))
            (emit! parser
                   (types/event types/document-end-event
                                start end nil nil nil
                                (not explicit) types/any-style))))))))

(defn- parse-buffer [tokens version-fn]
  (let [parser (make-parser tokens version-fn)
        first (current-token parser)]
    (when-not (= (token-type parser) types/stream-start-token)
      (parser-error parser "did not find expected <stream-start>"))
    (skip-token! parser)
    (emit! parser
           (types/event types/stream-start-event
                        (aget first types/token-start-mark)
                        (aget first types/token-end-mark)))
    (when (= (token-type parser) types/document-end-token)
      (parser-error parser
                    "expected the node content, but found <document end>"))
    (when-not (= (token-type parser) types/stream-end-token)
      (parse-document! parser true))
    (loop []
      (when-not (= (token-type parser) types/stream-end-token)
        (let [count (aget parser event-count-slot)
              previous (when (pos? count)
                         (aget (aget parser events-slot) (dec count)))
              directive? (contains? #{types/version-directive-token
                                      types/tag-directive-token}
                                    (token-type parser))]
          (when (and directive?
                     previous
                     (= (aget previous types/event-type)
                        types/document-end-event)
                     (aget previous types/event-implicit))
            (parser-error
             parser
             "expected <document end> before directives")))
        (parse-document! parser false)
        (recur)))
    (let [last (current-token parser)]
      (skip-token! parser)
      (emit! parser
             (types/event types/stream-end-event
                          (aget last types/token-start-mark)
                          (aget last types/token-end-mark))))
    parser))

(defn parse
  "Parse a scanner token stream into internal events."
  ([tokens]
   (parse tokens identity))
  ([tokens version-fn]
   (parse-buffer (object-array tokens) version-fn)))

(defn parse-token-buffer
  "Parse the scanner's internal token array without copying it."
  ([tokens]
   (parse-token-buffer tokens identity))
  ([tokens version-fn]
   (parse-buffer tokens version-fn)))

(defn parse-string
  "Scan and parse a YAML string into internal events."
  ([input]
   (parse-string input identity false))
  ([input version-fn]
   (parse-string input version-fn false))
  ([input version-fn parse-comments?]
   (let [scanned (scanner/scan input parse-comments?)
         parsed (parse-token-buffer (scanner/token-buffer scanned) version-fn)]
     (if parse-comments?
       [parsed (scanner/comments scanned)]
       parsed))))
