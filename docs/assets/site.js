/* Click a picture to see it full size in a new tab, where the browser can zoom. Pictures that are links already stay as they are. */
document.querySelectorAll("article img").forEach(function (img) {
  if (img.closest("a")) return;
  var link = document.createElement("a");
  link.href = img.src;
  link.target = "_blank";
  link.rel = "noopener";
  link.title = "Open full size";
  link.className = "zoom";
  img.replaceWith(link);
  link.appendChild(img);
});
