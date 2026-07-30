;; Derived from go-yaml internal/libyaml/yaml.go.
;; Copyright 2006-2010 Kirill Simonov
;; Copyright 2011-2019 Canonical Ltd
;; Copyright 2025 The go-yaml Project Contributors
;; SPDX-License-Identifier: Apache-2.0 AND MIT
(ns snakeyaml-engine.types)

;; Marks are packed values. The scanner creates several marks per token, so a
;; single integer behaves much more like SnakeYAML's small immutable Mark than
;; a fresh map. Internally lines and columns are one-based; the public boundary
;; converts them to SnakeYAML's zero-based coordinates.
(def mark-line-bits 16)
(def mark-index-shift 32)
(def mark-line-mask 0xFFFF)
(def mark-column-mask 0xFFFF)

(defn mark
  ([] (mark 0 1 1))
  ([index line column]
   (+ (bit-shift-left index mark-index-shift)
      (bit-shift-left line mark-line-bits)
      column)))

(defn copy-mark [m]
  m)

(defn mark-index-of [m]
  (bit-shift-right m mark-index-shift))

(defn mark-line-of [m]
  (bit-and (bit-shift-right m mark-line-bits)
           mark-line-mask))

(defn mark-column-of [m]
  (bit-and m mark-column-mask))

;; Token layout. Indexed arrays avoid a persistent map allocation for every
;; scanner token.
(def token-type 0)
(def token-start-mark 1)
(def token-end-mark 2)
(def token-value 3)
(def token-suffix 4)
(def token-prefix 5)
(def token-style 6)
(def token-major 7)
(def token-minor 8)

(defn token
  ([type start end]
   (object-array [type start end nil nil nil 0 0 0]))
  ([type start end value style]
   (object-array [type start end value nil nil style 0 0])))

(def no-token 0)
(def stream-start-token 1)
(def stream-end-token 2)
(def version-directive-token 3)
(def tag-directive-token 4)
(def document-start-token 5)
(def document-end-token 6)
(def block-sequence-start-token 7)
(def block-mapping-start-token 8)
(def block-end-token 9)
(def flow-sequence-start-token 10)
(def flow-sequence-end-token 11)
(def flow-mapping-start-token 12)
(def flow-mapping-end-token 13)
(def block-entry-token 14)
(def flow-entry-token 15)
(def key-token 16)
(def value-token 17)
(def alias-token 18)
(def anchor-token 19)
(def tag-token 20)
(def scalar-token 21)

;; Scalar and collection styles retain go-yaml's numeric values.
(def any-style 0)
(def plain-style 2)
(def single-quoted-style 4)
(def double-quoted-style 8)
(def literal-style 16)
(def folded-style 32)
(def block-sequence-style 1)
(def flow-sequence-style 2)
(def block-mapping-style 1)
(def flow-mapping-style 2)

;; Event layout.
(def event-type 0)
(def event-start-mark 1)
(def event-end-mark 2)
(def event-anchor 3)
(def event-tag 4)
(def event-value 5)
(def event-implicit 6)
(def event-style 7)
(def event-head-comment 8)
(def event-line-comment 9)
(def event-foot-comment 10)
(def event-tail-comment 11)
(def event-version 12)
(def event-tag-directives 13)

(def no-event 0)
(def stream-start-event 1)
(def stream-end-event 2)
(def document-start-event 3)
(def document-end-event 4)
(def alias-event 5)
(def scalar-event 6)
(def sequence-start-event 7)
(def sequence-end-event 8)
(def mapping-start-event 9)
(def mapping-end-event 10)
(def comment-event 11)

(def comment-type 12)

(defn event
  ([type start end]
   (object-array
    [type start end nil nil nil true any-style nil nil nil nil nil nil]))
  ([type start end anchor tag value implicit style]
   (object-array
    [type start end anchor tag value implicit style nil nil nil nil nil nil])))

(defn- assoc-some [m key value]
  (if (nil? value) m (assoc m key value)))

(defn- style-name [style]
  (case style
    0 :plain
    2 :plain
    4 :single-quoted
    8 :double-quoted
    16 :literal
    32 :folded
    :plain))

(defn mark->map [m]
  (when m
    {:line (dec (mark-line-of m))
     :column (dec (mark-column-of m))
     :index (mark-index-of m)}))

(defn- event-name [type]
  (case type
    1 :stream-start
    2 :stream-end
    3 :document-start
    4 :document-end
    5 :alias
    6 :scalar
    7 :sequence-start
    8 :sequence-end
    9 :mapping-start
    10 :mapping-end
    11 :comment))

(defn event->map
  "Convert one compact internal event to a reusable SnakeYAML-like map."
  ([e] (event->map e true))
  ([e use-marks?]
  (let [type (aget e event-type)
        base {:event (event-name type)}
        base (if use-marks?
               (assoc base
                      :start (mark->map (aget e event-start-mark))
                      :end (mark->map (aget e event-end-mark)))
               base)
        base (if (= type alias-event)
               base
               (assoc-some base :anchor (aget e event-anchor)))
        base (assoc-some base :tag (aget e event-tag))
        base (if (= type alias-event)
               (assoc-some base :alias (aget e event-anchor))
               base)
        base (if (and (or (= type document-start-event)
                          (= type document-end-event))
                      (not (aget e event-implicit)))
               (assoc base :explicit? true)
               base)
        base (if (= type document-start-event)
               (assoc-some base :version (aget e event-version))
               base)
        base (if (= type scalar-event)
               (assoc base
                      :value (or (aget e event-value) "")
                      :implicit? (boolean (aget e event-implicit))
                      :style (style-name (aget e event-style)))
               base)
        style (aget e event-style)
        base (if (= type comment-event)
               (assoc base
                      :value (or (aget e event-value) "")
                      :comment-type (aget e comment-type))
               base)]
    (if (or (= type sequence-start-event)
            (= type mapping-start-event))
      (assoc base
             :flow? (= style 2)
             :implicit? (boolean (aget e event-implicit)))
      base))))
