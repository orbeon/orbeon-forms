<p:config xmlns:p="http://www.orbeon.com/oxf/pipeline"
          xmlns:oxf="http://www.orbeon.com/oxf/processors">

    <p:param type="output" name="data"/>

    <p:processor name="oxf:identity">
        <p:input name="data" href="../note.xml"/>
        <p:output name="data" ref="data"/>
    </p:processor>

</p:config>
