// Executes the shortcut's actual regular expressions with Apple's Foundation/ICU.
import Foundation

let source = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let plist = try PropertyListSerialization.propertyList(from: source, format: nil) as! [String: Any]
let actions = plist["WFWorkflowActions"] as! [[String: Any]]
let patterns = actions.compactMap { action -> (NSRegularExpression, String)? in
    guard action["WFWorkflowActionIdentifier"] as? String == "is.workflow.actions.text.replace",
          let p = action["WFWorkflowActionParameters"] as? [String: Any],
          p["WFReplaceTextRegularExpression"] as? Bool == true,
          let pattern = p["WFReplaceTextFind"] as? String, let replacement = p["WFReplaceTextReplace"] as? String else { return nil }
    return (try! NSRegularExpression(pattern: pattern, options: [.caseInsensitive]), replacement)
}
func mask(_ input: String) -> String {
    patterns.reduce(input) { text, rule in rule.0.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: rule.1) }
}
precondition(patterns.count == 3)
precondition(mask("🙂 contact foo@example.com") == "🙂 contact [식별정보]")
precondition(mask("전화 010-1234-5678") == "전화 [식별정보]")
precondition(mask("샘플님, 금요일에 만나요") == "[이름]님, 금요일에 만나요")
precondition(mask("병원에서 오후에 만나요") == "[민감 내용]")
precondition(mask("내일 회의 자료 준비") == "내일 회의 자료 준비")
print("Privacy pattern fixtures passed.")
