import plistlib
from pathlib import Path
import unittest

from build import build, uid


class TemplateTests(unittest.TestCase):
    def setUp(self):
        self.workflow = build()
        self.actions = self.workflow["WFWorkflowActions"]
        self.params = {a["WFWorkflowActionParameters"]["UUID"]: a["WFWorkflowActionParameters"] for a in self.actions}

    def test_blank_settings_and_source(self):
        for q in self.workflow["WFWorkflowImportQuestions"]:
            self.assertEqual(self.actions[q["ActionIndex"]]["WFWorkflowActionParameters"][q["ParameterKey"]], "")
        trigger, = self.workflow["WFWorkflowTriggers"]
        self.assertEqual(trigger["WFTriggerSerializedParameters"]["SelectedApps"]["BundleIdentifier"], "com.iwilab.KakaoTalk")
        source = Path(__file__).with_name("TalkPlugin-Drive.unsigned.plist").read_bytes()
        self.assertEqual(plistlib.loads(source), self.workflow)

    def test_file_and_network_fields(self):
        def refs(key):
            return [v["OutputUUID"] for v in self.params[uid(key)]["WFTextActionText"]["Value"]["attachmentsByRange"].values()]
        self.assertEqual(refs("envelope"), [uid(x) for x in ("id", "date", "room", "masked-b64")])
        self.assertEqual(self.params[uid("masked-b64")]["WFInput"]["Value"]["OutputUUID"], uid("names"))
        self.assertEqual(refs("request"), [uid("key"), uid("read-draft")])
        self.assertEqual(self.params[uid("enqueue")]["WFInput"]["Value"]["OutputUUID"], uid("envelope"))
        self.assertEqual(self.params[uid("send")]["WFRequestVariable"]["Value"]["OutputUUID"], uid("request"))
        url = self.params[uid("send")]["WFURL"]["Value"]["attachmentsByRange"]["{0, 1}"]
        self.assertEqual(url["OutputUUID"], uid("url"))
        self.assertEqual(self.params[uid("remove-acked")]["WFInput"]["Value"]["VariableName"], "Repeat Item")

    def test_valid_references_and_nested_ack(self):
        seen, groups = set(), []
        def walk(node):
            if isinstance(node, dict):
                if node.get("Type") == "ActionOutput":
                    self.assertIn(node["OutputUUID"], seen)
                for child in node.values(): walk(child)
            if isinstance(node, list):
                for child in node: walk(child)
        for action in self.actions:
            p = action["WFWorkflowActionParameters"]
            walk(p)
            mode, group = p.get("WFControlFlowMode"), p.get("GroupingIdentifier")
            if mode == 0: groups.append(group)
            if mode == 1: self.assertEqual(groups[-1], group)
            if mode == 2: self.assertEqual(groups.pop(), group)
            if p["UUID"] == uid("remove-acked"): self.assertEqual(groups[-1], uid("ack"))
            self.assertNotIn(p["UUID"], seen)
            seen.add(p["UUID"])
        self.assertEqual(groups, [])


if __name__ == "__main__":
    unittest.main()
