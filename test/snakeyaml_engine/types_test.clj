(ns snakeyaml-engine.types-test
  (:require [clojure.test :refer [deftest is]]
            [snakeyaml-engine.types :as t]))

(deftest event-map-shape
  (is (= {:event :stream-start
          :start {:line 0 :column 0 :index 0}
          :end {:line 0 :column 0 :index 0}}
         (t/event->map (t/event t/stream-start-event (t/mark) (t/mark)))))
  (is (= {:event :scalar :anchor "a" :tag "!x"
          :start {:line 0 :column 0 :index 0}
          :end {:line 0 :column 0 :index 0}
          :value "value" :style :literal :implicit? true}
         (t/event->map
          (t/event t/scalar-event (t/mark) (t/mark)
                   "a" "!x" "value" true t/literal-style))))
  (is (= {:event :mapping-start :flow? true :implicit? true
          :start {:line 0 :column 0 :index 0}
          :end {:line 0 :column 0 :index 0}}
         (t/event->map
          (t/event t/mapping-start-event (t/mark) (t/mark)
                   nil nil nil true t/flow-mapping-style))))
  (is (= {:event :scalar :value "plain" :style :plain :implicit? true
          :start {:line 0 :column 0 :index 0}
          :end {:line 0 :column 0 :index 0}}
         (t/event->map
          (t/event t/scalar-event (t/mark) (t/mark)
                   nil nil "plain" true t/plain-style))))
  (is (= {:event :alias :alias "name"
          :start {:line 0 :column 0 :index 0}
          :end {:line 0 :column 0 :index 0}}
         (t/event->map
          (t/event t/alias-event (t/mark) (t/mark)
                   "name" nil nil true t/any-style))))
  (is (= {:event :document-start :explicit? true :version "1.2"
          :start {:line 0 :column 0 :index 0}
          :end {:line 0 :column 0 :index 0}}
         (let [event (t/event t/document-start-event (t/mark) (t/mark)
                              nil nil nil false t/any-style)]
           (aset event t/event-version "1.2")
           (t/event->map event)))))
