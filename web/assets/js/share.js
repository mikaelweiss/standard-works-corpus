import {marked} from "../vendor/marked"
import DOMPurify from "../vendor/purify"

DOMPurify.addHook("afterSanitizeAttributes", node => {
  if (node.tagName === "A") {
    node.setAttribute("target", "_blank")
    node.setAttribute("rel", "noopener noreferrer nofollow")
  }
})

for (const element of document.querySelectorAll("[data-markdown]")) {
  element.innerHTML = DOMPurify.sanitize(marked.parse(element.textContent, {gfm: true}))
  element.classList.remove("whitespace-pre-wrap")
}
