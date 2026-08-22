# LLMBase User Manual (the PDF is a build product; never commit it)
#
#   make        build manual.pdf (pdflatex x2 + makeindex + final pass)
#   make clean  remove intermediate files
#   make realclean  also remove the PDF

TEX      = pdflatex -interaction=nonstopmode -halt-on-error
MAIN     = manual
CHAPTERS = $(wildcard chapters/*.tex)

$(MAIN).pdf: $(MAIN).tex $(CHAPTERS)
	$(TEX) $(MAIN).tex
	makeindex $(MAIN).idx
	$(TEX) $(MAIN).tex
	$(TEX) $(MAIN).tex

clean:
	rm -f $(MAIN).aux $(MAIN).log $(MAIN).toc $(MAIN).idx $(MAIN).ilg \
	      $(MAIN).ind $(MAIN).out $(MAIN).lof $(MAIN).lot

realclean: clean
	rm -f $(MAIN).pdf

.PHONY: clean realclean
