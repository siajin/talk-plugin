"""Build the iOS 27 workflow with deterministic UUIDs and empty personal settings."""
from pathlib import Path
import plistlib
import uuid

ROOT = Path(__file__).resolve().parent
TRIGGER = "WFNotificationTrigger"
SENSITIVE = r"(?is)\A.*(?:항암|병원|진단|수술|질환|투약|처방|정신과|임신|종교|성적\s*지향|비밀번호|패스워드|인증\s*(?:번호|코드)|계좌|주민\s*등록|일회용\s*비밀|\b(?:otp|password|pin)\b).*\z"
IDENTIFIERS = r"(?i)(?:https?://|www\.)[^\s]+|[\w.+%-]+@[\w.-]+\.[a-z]{2,}|[@＠][\p{L}\p{N}_.-]+|(?:\+?\d[\s()./-]*){6,}\d|[a-z]{1,4}\d{6,}|[가-힣0-9·]+(?:대로|번길|로|길)\s*\d+(?:-\d+)?"
NAMES = r"(?<![가-힣])[가-힣]{2,4}(?=\s*(?:팀장님|선생님|대리님|과장님|님|씨)(?![가-힣]))|(?<![가-힣])[김이박최정강조윤장임한오서신권황안송류전홍고문양손배백허유남심노하곽성차주우구민진지엄채원천방공][가-힣]{1,2}(?=(?:에게|한테|께서|이랑|하고|님|씨)(?![가-힣]))"


def uid(name):
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "https://github.com/siajin/talk-plugin/shortcuts/" + name)).upper()


def output(name):
    return {"Type": "ActionOutput", "OutputUUID": uid(name)}


def notice(prop):
    return {"Type": "TriggerOutput", "TriggerIdentifier": TRIGGER, "Aggrandizements": [
        {"Type": "WFPropertyVariableAggrandizement", "PropertyName": prop}]}


def token(value):
    return {"WFSerializationType": "WFTextTokenAttachment", "Value": value}


def mixed(*parts):
    string, attachments = "", {}
    for part in parts:
        if isinstance(part, dict):
            attachments["{%d, 1}" % (len(string.encode("utf-16-le")) // 2)] = part
            string += "\ufffc"
        else:
            string += part
    return {"WFSerializationType": "WFTextTokenString", "Value": {"string": string, "attachmentsByRange": attachments}}


def build():
    actions, questions = [], []

    def action(name, kind, **parameters):
        parameters["UUID"] = uid(name)
        actions.append({"WFWorkflowActionIdentifier": "is.workflow.actions." + kind, "WFWorkflowActionParameters": parameters})
        return output(name)

    def text(name, *parts):
        return action(name, "gettext", WFTextActionText=mixed(*parts))

    def setting(name, prompt):
        questions.append({"ActionIndex": len(actions), "Category": "Parameter", "ParameterKey": "WFTextActionText",
                          "Text": prompt, "DefaultValue": ""})
        return action(name, "gettext", WFTextActionText="")

    def start(name, value, code, **params):
        action(name, "conditional", GroupingIdentifier=uid(name), WFControlFlowMode=0, WFCondition=code,
               WFInput={"Type": "Variable", "Variable": token(value)}, **params)

    def end(name):
        return action(name+"-end", "conditional", GroupingIdentifier=uid(name), WFControlFlowMode=2)

    def replace(name, source, pattern, replacement, regex=True):
        return action(name, "text.replace", WFInput=mixed(source), WFReplaceTextFind=pattern,
                      WFReplaceTextReplace=replacement, WFReplaceTextCaseSensitive=False,
                      WFReplaceTextRegularExpression=regex)

    def encode(name, value):
        return action(name, "base64encode", WFInput=token(value), WFEncodeMode="Encode", WFBase64LineBreakMode="None")

    def digest(name, *parts):
        return action(name, "hash", WFHashType="SHA256", WFInput=token(text(name+"-input", *parts)))

    url = setting("url", "본인의 Google Apps Script 웹 앱 주소(/exec)를 붙여 넣으세요.")
    key = setting("key", "본인 프로젝트에서 발급받은 쓰기 키를 붙여 넣으세요.")
    for label, value, pattern in [
        ("url", url, r"\Ahttps://script\.google\.com/macros/s/[A-Za-z0-9_-]+/exec\z"),
        ("key", key, r"\A[a-f0-9]{64}\z")]:
        valid = action(label+"-match", "text.match", text=mixed(value), WFMatchTextPattern=pattern, ShowWhenRun=False)
        start(label+"-invalid", valid, 101)
        action(label+"-warning", "notification", WFNotificationActionTitle="톡플러그인 설정", WFNotificationActionBody="개인 연결 주소와 쓰기 키를 확인하세요.")
        action(label+"-stop", "exit")
        end(label+"-invalid")

    # Only masked drafts enter this queue. It intentionally contains no connection credentials.
    queue_name = digest("queue-namespace", "queue:", key)
    folder = action("folder", "file.createfolder", WFFilePath=mixed("TokPlugin-", queue_name),
                    WFFolder={"displayName": "Shortcuts", "filename": "Documents",
                              "fileLocation": {"relativeSubpath": "", "WFFileLocationType": "Shortcuts"}})
    raw = text("body", notice("Body"))
    start("has-body", raw, 100)
    start("has-date", text("original-date", notice("Date")), 100)
    date = action("date", "format.date", WFDate=token(notice("Date")), WFDateFormatStyle="Custom",
                  WFDateFormat="yyyy-MM-dd'T'HH:mm:ss.SSSXXXXX", WFLocale="en_US_POSIX")
    title, subtitle = text("title", notice("Title")), text("subtitle", notice("Subtitle"))
    room = digest("room", key, ":room:", title)
    fields = [encode("id-"+name, field) for name, field in [("title", title), ("sub", subtitle), ("body", raw)]]
    event = digest("id", key, ":event:", date, ":", fields[0], ":", fields[1], ":", fields[2])
    masked = replace("sensitive", raw, SENSITIVE, "[민감 내용]")
    for name, field in [("title", title), ("subtitle", subtitle)]:
        start("present-"+name, field, 100)
        replace("mask-"+name, masked, mixed(field), "[이름]", False)
        action("else-"+name, "conditional", GroupingIdentifier=uid("present-"+name), WFControlFlowMode=1)
        text("keep-"+name, masked)
        masked = end("present-"+name)
    masked = replace("identifiers", masked, IDENTIFIERS, "[식별정보]")
    masked = replace("names", masked, NAMES, "[이름]")
    envelope = text("envelope", event, "\n", date, "\n", room, "\n", encode("masked-b64", masked))
    action("enqueue", "documentpicker.save", WFInput=token(envelope), WFFolder=token(folder),
           WFFileDestinationPath=mixed(event, ".txt"), WFAskWhereToSave=False, WFSaveFileOverwrite=True)
    end("has-date")
    end("has-body")

    files = action("files", "file.getfoldercontents", WFFolder=token(folder), Recursive=False)
    action("loop", "repeat.each", GroupingIdentifier=uid("loop"), WFControlFlowMode=0, WFInput=token(files))
    item = {"Type": "Variable", "VariableName": "Repeat Item"}
    queued = action("read-draft", "detect.text", WFInput=token(item))
    event_id = action("read-id", "text.match", text=mixed(queued), WFMatchTextPattern=r"\A[0-9a-fA-F]{64}(?=\n)", ShowWhenRun=False)
    start("valid-draft", event_id, 100)
    post = text("request", key, "\n", queued)
    response = action("send", "downloadurl", WFURL=mixed(url), WFHTTPMethod="POST", WFHTTPBodyType="File",
                      WFRequestVariable=token(post))
    reply = action("response-text", "detect.text", WFInput=token(response))
    start("ack", reply, 4, WFConditionalActionString=mixed("OK ", event_id))
    action("remove-acked", "file.delete", WFInput=token(item), WFDeleteImmediatelyDelete=True)
    action("else-ack", "conditional", GroupingIdentifier=uid("ack"), WFControlFlowMode=1)
    action("pending", "notification", WFNotificationActionTitle="톡플러그인", WFNotificationActionBody="Drive 저장 대기 중입니다. 연결 설정을 확인한 뒤 다시 실행하세요.")
    action("stop-after-error", "exit")
    end("ack")
    end("valid-draft")
    action("loop-end", "repeat.each", GroupingIdentifier=uid("loop"), WFControlFlowMode=2)
    return {"WFWorkflowClientVersion": "5037.109", "WFWorkflowMinimumClientVersion": 900,
            "WFWorkflowMinimumClientVersionString": "900", "WFWorkflowName": "카톡 알림을 내 Drive에",
            "WFWorkflowIcon": {"WFWorkflowIconStartColor": 463140863, "WFWorkflowIconGlyphNumber": 61440},
            "WFWorkflowTypes": ["WFWorkflowTypeShowInSearch"], "WFWorkflowHasShortcutInputVariables": True,
            "WFWorkflowInputContentItemClasses": [], "WFWorkflowOutputContentItemClasses": [],
            "WFWorkflowHasOutputFallback": False, "WFWorkflowImportQuestions": questions,
            "WFWorkflowTriggers": [{"WFTriggerIdentifier": TRIGGER, "WFTriggerUUID": uid("trigger"),
                                    "WFTriggerSerializedParameters": {"SelectedApps": {
                                        "BundleIdentifier": "com.iwilab.KakaoTalk", "Name": "카카오톡", "TeamIdentifier": "None"}}}],
            "WFWorkflowActions": actions}


if __name__ == "__main__":
    (ROOT / "TalkPlugin-Drive.unsigned.plist").write_bytes(plistlib.dumps(build(), sort_keys=False))
